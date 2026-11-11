package io.karatelabs.ext.testflow.automation;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.intake.SourceManifest;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class AssetFixtures {
   static Workspace openApiRuleAndTwinInputs(Path root) throws Exception {
      Workspace workspace = Workspace.create(root, "assets");
      index(workspace, Map.of("assets/openapi.json", "{\"openapi\":\"3.0.0\",\"info\":{\"title\":\"Orders\",\"version\":\"1\"},\"paths\":{\"/orders\":{\"get\":{\"responses\":{\"200\":{\"description\":\"ok\"}}}}}}",
         "assets/rule.txt", "Rule.check proves internal model consistency only",
         "assets/twin.json", "{\"states\":[\"new\",\"paid\"]}"));
      return workspace;
   }

   static void index(Workspace workspace, Map<String, String> inputs) throws Exception {
      List<Map<String, Object>> auxiliary = new ArrayList<>();
      Path manifest = workspace.resolve("source/source-manifest.json");
      Map<String, Object> document;
      if (Files.exists(manifest)) {
         @SuppressWarnings("unchecked") Map<String, Object> parsed = (Map<String, Object>) Json.parseStrict(Files.readString(manifest));
         document = new LinkedHashMap<>(parsed);
         @SuppressWarnings("unchecked") List<Map<String, Object>> old = (List<Map<String, Object>>) document.get("auxiliaryInputs");
         auxiliary.addAll(old);
      } else {
         document = new LinkedHashMap<>(new SourceManifest(SourceManifest.SCHEMA, workspace.flowId(), List.of(), List.of()).toMap());
      }
      for (var input : inputs.entrySet()) {
         Path path = workspace.projectRoot().resolve(input.getKey());
         Files.createDirectories(path.getParent());
         byte[] bytes = input.getValue().getBytes(StandardCharsets.UTF_8);
         Files.write(path, bytes);
         auxiliary.add(new SourceManifest.AuxiliaryInput(input.getKey(), SourceManifest.formatOf(input.getKey()),
            Sha256.a(bytes), bytes.length).toMap());
      }
      document.put("auxiliaryInputs", auxiliary);
      workspace.replaceAtomic("source/source-manifest.json", Json.of(document).toString().getBytes(StandardCharsets.UTF_8));
   }

   static Object request(Workspace workspace, Map<String, String> assets, AuthoringContext context) {
      return ConditionalChannelTest.assertDoesNotThrow(() -> Class.forName(
         "io.karatelabs.ext.testflow.automation.AssetWorkflowRequest")
         .getConstructor(Workspace.class, Map.class, AuthoringContext.class).newInstance(workspace, assets, context));
   }

   static Object prepare(Workspace workspace, Map<String, String> assets, AuthoringContext context) {
      Object request = request(workspace, assets, context);
      Object service = ConditionalChannelTest.assertDoesNotThrow(() -> Class.forName(
         "io.karatelabs.ext.testflow.automation.ConditionalAssetWorkflowService").getConstructor().newInstance());
      try {
         return service.getClass().getMethod("prepare", request.getClass()).invoke(service, request);
      } catch (java.lang.reflect.InvocationTargetException e) {
         if (e.getCause() instanceof RuntimeException cause) throw cause;
         throw new IllegalStateException(e.getCause());
      } catch (ReflectiveOperationException e) {
         throw new AssertionError(e);
      }
   }
}
