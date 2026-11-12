package io.karatelabs.ext.testflow.skills;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class ControlledEvaluationConfigTest {
   @Rule public TemporaryFolder temp = new TemporaryFolder();

   @Test public void existingControllerTemplateAcceptsOnlySelectedCredentialAndValidatesKaratePins() throws Exception {
      Path root = temp.newFolder().toPath();
      String template = "# Controller template, never shell source\nANTHROPIC_API_KEY='FakeKey-OnlyForLoopback123'\n"
         + "OPENAI_API_KEY=\nOPENROUTER_API_KEY=\nOLLAMA_API_KEY=\n"
         + "KARATE_LLM_MODEL=deepseek-flash\nKARATE_LLM_ENDPOINT=https://api.deepseek.com/anthropic\n"
         + "# ANTHROPIC_BASE_URL=https://other.invalid\n";
      Files.writeString(root.resolve("fixture.env"), template);
      assertEquals("https://api.deepseek.com/anthropic/v1/messages", ControlledEvaluationConfig.load(root, "fixture.env").endpoint().toString());
      for (String altered : new String[]{template.replace("deepseek-flash", "other-model"),
         template.replace("KARATE_LLM_ENDPOINT=https://api.deepseek.com/anthropic", "KARATE_LLM_ENDPOINT=https://other.invalid/anthropic"),
         template.replace("OPENAI_API_KEY=", "OPENAI_API_KEY=UnselectedCredential123"),
         template + "ANTHROPIC_BASE_URL=https://other.invalid\n", template + "KARATE_LLM_MODEL=deepseek-flash\n"}) {
         Files.writeString(root.resolve("fixture.env"), altered);
         assertThrows(IllegalArgumentException.class, () -> ControlledEvaluationConfig.load(root, "fixture.env"));
      }
   }

   @Test public void literalConfigPinsServiceProtocolEndpointAndRedactsSelectedSecret() throws Exception {
      Path root = temp.newFolder().toPath();
      Files.writeString(root.resolve("fixture.env"), "# only literal data\nANTHROPIC_API_KEY='FakeKey-OnlyForLoopback123'\n"
         + "KARATE_LLM_ENDPOINT=\"https://api.deepseek.com/anthropic\"\nKARATE_LLM_MODEL=deepseek-flash\n");
      var config = ControlledEvaluationConfig.load(root, "fixture.env");
      assertEquals("https://api.deepseek.com/anthropic/v1/messages", config.endpoint().toString());
      assertEquals("deepseek", config.identity().get("service"));
      assertEquals("anthropic-compatible", config.identity().get("wireProtocol"));
      assertEquals("deepseek-flash", config.identity().get("model"));
      assertFalse(config.redactor().apply("echo FakeKey-OnlyForLoopback123").contains("FakeKey-OnlyForLoopback123"));
      assertFalse(config.toString().contains("FakeKey-OnlyForLoopback123"));
   }

   @Test public void rejectsAmbiguityExecutableSyntaxAndUnapprovedIdentityWithoutLeakingValues() throws Exception {
      Path root = temp.newFolder().toPath();
      for (String content : new String[]{
         "ANTHROPIC_API_KEY=\"unmatched", "export ANTHROPIC_API_KEY=FakeKeyForConfig123",
         "ANTHROPIC_API_KEY=$(touch injected)", "ANTHROPIC_API_KEY=`id`", "ANTHROPIC_API_KEY=${HOME}",
         "ANTHROPIC_API_KEY=FakeKeyForConfig123\nANTHROPIC_API_KEY=other", "UNKNOWN=FakeKeyForConfig123",
         "ANTHROPIC_API_KEY=FakeKeyForConfig123 # inline", "ANTHROPIC_API_KEY=FakeKeyForConfig123;cmd",
         "ANTHROPIC_API_KEY=FakeKeyForConfig123\nANTHROPIC_MODEL=other",
         "ANTHROPIC_API_KEY=FakeKeyForConfig123\nANTHROPIC_BASE_URL=http://api.deepseek.com/anthropic",
         "ANTHROPIC_API_KEY=FakeKeyForConfig123\nANTHROPIC_BASE_URL=https://user@api.deepseek.com/anthropic",
         "ANTHROPIC_API_KEY=FakeKeyForConfig123\nANTHROPIC_BASE_URL=https://api.deepseek.com/anthropic?x=y",
         "ANTHROPIC_API_KEY=FakeKeyForConfig123\nANTHROPIC_BASE_URL=https://api.deepseek.com/anthropic#x",
         "ANTHROPIC_API_KEY=FakeKeyForConfig123\nANTHROPIC_BASE_URL=https://api.deepseek.com/v1/messages",
         "ANTHROPIC_API_KEY=FakeKeyForConfig123\nANTHROPIC_BASE_URL=https://evil.invalid/anthropic", ""}) {
         Files.writeString(root.resolve("fixture.env"), content);
         var error = assertThrows(IllegalArgumentException.class, () -> ControlledEvaluationConfig.load(root, "fixture.env"));
         assertFalse(error.toString().contains("FakeKeyForConfig123"));
      }
      assertFalse(Files.exists(root.resolve("injected")));
   }

   @Test public void fileMustBeBoundedRegularConfinedAndFreeOfSymlinkAncestors() throws Exception {
      Path root = temp.newFolder().toPath(), outside = temp.newFile().toPath();
      Files.writeString(outside, "ANTHROPIC_API_KEY=FakeKeyForConfig123");
      Files.createSymbolicLink(root.resolve("link.env"), outside);
      assertThrows(IllegalArgumentException.class, () -> ControlledEvaluationConfig.load(root, "link.env"));
      assertThrows(IllegalArgumentException.class, () -> ControlledEvaluationConfig.load(root, "../outside"));
      assertThrows(IllegalArgumentException.class, () -> ControlledEvaluationConfig.load(root, outside.toString()));
      Files.createDirectory(root.resolve("directory"));
      assertThrows(IllegalArgumentException.class, () -> ControlledEvaluationConfig.load(root, "directory"));
      Files.writeString(root.resolve("big.env"), "#".repeat(16385));
      assertThrows(IllegalArgumentException.class, () -> ControlledEvaluationConfig.load(root, "big.env"));
      Files.createSymbolicLink(root.resolve("linked"), outside.getParent());
      assertThrows(IllegalArgumentException.class, () -> ControlledEvaluationConfig.load(root, "linked/" + outside.getFileName()));
   }
}
