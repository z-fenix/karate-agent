package io.karatelabs.ext.testflow.stage;

import java.lang.reflect.InvocationTargetException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import static org.junit.Assert.*;

/** Reflection keeps the pre-implementation RED executable, not a compiler failure. */
public final class SkillRoutingFixtures {
   private SkillRoutingFixtures() { }
   public static final Set<String> ORIGINAL = Set.of("getting-started", "cli", "launch", "api",
      "assertions", "grpc", "kafka", "websocket", "mock", "migration", "coverage",
      "rule-authoring", "rating-setup", "twin-authoring", "app-authoring", "requirements", "link",
      "review", "record-to-check", "record-to-api", "markup", "api-governance",
      "scaffold-from-openapi", "scaffold-from-asyncapi");
   public static final Set<String> QA = Set.of("test-flow", "requirement-clarification-test",
      "requirement-test-workbench", "test-case-quality-audit", "prd-to-xmind-testcases",
      "ai-test-workflow-toolbox-skill");

   static Class<?> type(String name) {
      try { return Class.forName("io.karatelabs.ext.testflow.stage." + name); }
      catch (ClassNotFoundException e) { throw new AssertionError("missing packaged resource/routing API: " + name, e); }
   }
   static Object create(String name) {
      try { return type(name).getConstructor().newInstance(); }
      catch (ReflectiveOperationException e) { throw new AssertionError(e); }
   }
   static Object call(Object target, String method, Object... args) {
      try {
         for (var candidate : target.getClass().getMethods()) {
            if (candidate.getName().equals(method) && candidate.getParameterCount() == args.length)
               return candidate.invoke(target, args);
         }
         throw new AssertionError("missing method " + method);
      } catch (InvocationTargetException e) {
         if (e.getCause() instanceof RuntimeException cause) throw cause;
         throw new AssertionError(e.getCause());
      } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
   }
   static Object context(Set<String> evidence, Set<String> extensions, Set<String> services) {
      try { return type("SkillRoutingContext").getConstructor(Set.class, Set.class, Set.class)
         .newInstance(evidence, extensions, services); }
      catch (ReflectiveOperationException e) { throw new AssertionError(e); }
   }
   static Object markdownPrototypeWithoutRecording() {
      return context(Set.of("rest", "web", "document-prototype"), Set.of(), Set.of());
   }
   static Plan route(String evidence) { return route(new String[]{evidence}); }
   static Plan route(String... evidence) {
      return route(context(Set.of(evidence), Set.of(), Set.of()));
   }
   static Plan route(Object context) { return new Plan(call(create("TestFlowSkillRouter"), "route", context)); }
   record Plan(Object value) {
      boolean includes(String skill) { return (boolean) call(value, "includes", skill); }
      boolean at(String skill, String stage) { return (boolean) call(value, "containsAt", skill, stage); }
      String exclusion(String skill) { return (String) call(call(value, "exclusion", skill), "reason"); }
      String directWeb() { return (String) call(value, "directWebAuthoringStage"); }
      List<?> entries() { return (List<?>) call(value, "entries"); }
   }
   @SuppressWarnings("unchecked")
   static Map<String, String> resources(String stage, String... evidence) {
      return (Map<String, String>) call(create("SkillResourceRepository"), "resourcesForStage", stage,
         context(Set.of(evidence), Set.of(), Set.of()));
   }
}
