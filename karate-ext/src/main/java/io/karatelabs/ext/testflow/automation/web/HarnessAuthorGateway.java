package io.karatelabs.ext.testflow.automation.web;

import io.karatelabs.ext.max.jsapi.Harness;
import io.karatelabs.js.JavaInvokable;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The only boundary through which recording-backed Web authoring may invoke the harness.
 *
 * <p>The production implementation calls {@code Harness.author} through its JSAPI
 * ({@code harness.jsGet("author")}); it never calls a private Java method or a live model directly.
 * Unit tests inject a deterministic gateway and never reach a model or browser.</p>
 */
@FunctionalInterface
public interface HarnessAuthorGateway {

   Map<String, Object> author(String recordingRunId, Map<String, Object> options);

   /** Production gateway: invoke the already-published {@code Harness.author} JSAPI verb. */
   static HarnessAuthorGateway jsapi(Path projectRoot) {
      return (recordingRunId, options) -> {
         Harness harness = new Harness(projectRoot);
         Object author = harness.jsGet("author");
         if (!(author instanceof JavaInvokable callable)) {
            return Map.of("error", "Harness.author is not available on this runtime");
         }
         Object result = callable.invoke(new Object[]{recordingRunId, options});
         if (result instanceof Map<?, ?> map) {
            Map<String, Object> copy = new LinkedHashMap<>();
            map.forEach((key, value) -> copy.put(String.valueOf(key), value));
            return copy;
         }
         return Map.of("error", "Harness.author returned no result");
      };
   }
}
