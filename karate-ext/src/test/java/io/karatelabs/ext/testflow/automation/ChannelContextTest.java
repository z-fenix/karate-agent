package io.karatelabs.ext.testflow.automation;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/** Shared Task 1 raw-secret recognition used by channels and candidate-source validation. */
public class ChannelContextTest {

   @Test
   public void recognizedRawSecretShapesAreDetectedWhenEmbeddedInText() {
      for (String secret : List.of(
         "Bearer abcdefghij",
         "sk_live_123456",
         "pk_live_123456",
         "AIzaSyD-1234567890abcdef",
         "ASIA1234567890",
         "gho_1234567890",
         "github_pat_1234567890",
         "xoxp-1234567890",
         "ya29.abcdefghij",
         "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxIn0.signature",
         "-----BEGIN PRIVATE KEY-----")) {
         assertTrue("must recognize embedded " + secret,
            ChannelContext.containsRawSecret("request {\"token\":\"" + secret + "\"}"));
         assertTrue(ChannelContext.isRecognizedRawSecret(secret));
      }
      assertFalse(ChannelContext.containsRawSecret("request {\"token\":\"secret://qa/user\"}"));
      assertFalse(ChannelContext.isRecognizedRawSecret("secret://qa/user"));
   }

   @Test
   public void onlyExplicitSecretReferencesAreReferences() {
      assertTrue(ChannelContext.isExplicitSecretReference("secret://qa/user"));
      assertFalse(ChannelContext.isExplicitSecretReference("qa/user"));
      assertFalse(ChannelContext.isExplicitSecretReference("Bearer abc"));

      ChannelContext context = ChannelContext.of(Map.of(), Map.of(), Set.of(),
         List.of("secret://qa/user"));
      assertTrue(context.secretReferences().contains("secret://qa/user"));
      assertThrows(IllegalArgumentException.class, () -> ChannelContext.of(Map.of(), Map.of(),
         Set.of(), List.of("Bearer abc")));
   }
}
