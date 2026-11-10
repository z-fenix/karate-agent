package io.karatelabs.ext.testflow.requirements;

import io.karatelabs.ext.common.help.ClasspathTextLoader;
import io.karatelabs.ext.requirements.jsapi.Requirement;
import io.karatelabs.js.JavaInvokable;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * Calls the existing {@code Requirement} JS dispatch in-process, so clarification drafts are
 * graded by the real structural/lexical lint rather than a copy of its rules.
 */
public final class KarateRequirementGateway implements RequirementGateway {

   @Override
   public Map<String, Object> lint(Path requirementsFile) {
      if (requirementsFile == null) {
         throw new IllegalArgumentException("requirementsFile is required");
      }
      Path absolute = requirementsFile.toAbsolutePath().normalize();
      Requirement requirement = new Requirement(null, List.of(absolute), null);
      Object lint = requirement.jsGet("lint");
      if (!(lint instanceof JavaInvokable invokable)) {
         throw new IllegalStateException("Requirement.lint is not available through its JsDispatch");
      }
      Object result = invokable.invoke();
      if (!(result instanceof Map<?, ?> map)) {
         throw new IllegalStateException("Requirement.lint returned a non-object result: " + result);
      }
      @SuppressWarnings("unchecked")
      Map<String, Object> cast = (Map<String, Object>) map;
      return cast;
   }

   @Override
   public String semanticReviewResource() {
      return ClasspathTextLoader.a(SEMANTIC_REVIEW_RESOURCE);
   }
}
