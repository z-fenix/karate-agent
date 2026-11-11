package io.karatelabs.ext.testflow.stage;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/** Explicit §11 policy for all 24 original skills plus the six QA resources. */
public final class TestFlowSkillRouter {
   private static final List<String> ORDER = List.of("INITIALIZING", "CLARIFYING", "DESIGNING",
      "REGRESSION_SCOPE", "AUDITING", "AUTHORING", "TECHNICAL_REVIEW", "DRY_RUN", "RUNNING",
      "POST_RUN", "DIAGNOSING", "REPAIRING", "READINESS", "AUXILIARY", "EXCLUDED");
   private record Rule(String skill, String stage, List<String> evidence, List<String> inputs,
                       List<String> outputs, String exclusion, List<String> references,
                       Predicate<SkillRoutingContext> active) { }
   private static Rule rule(String skill, String stage, String input, String output,
                            String exclusion, Predicate<SkillRoutingContext> active,
                            List<String> evidence, String... references) {
      return new Rule(skill, stage, evidence, List.of(input.split(";")), List.of(output.split(";")),
         exclusion, List.of(references), active);
   }
   private static Rule trunk(String skill, String stage, String input, String output, String... refs) {
      return rule(skill, stage, input, output, "not-in-stage", c -> true, List.of("main-workflow"), refs);
   }
   private static Rule conditional(String skill, String stage, String input, String output,
                                   String... facts) {
      return rule(skill, stage, input, output, "condition-not-met", c -> c.has(facts), List.of(facts));
   }
   private static final List<Rule> RULES = List.of(
      rule("getting-started", "INITIALIZING", "explicit initialization;Java/Maven/Gradle target", "project bootstrap, before authoring",
         "initialization-not-required-or-cli-selected", c -> c.has("initialize", "java-project") && !c.has("standalone"), List.of("initialize", "java-project")),
      conditional("cli", "INITIALIZING", "explicit initialization;standalone/non-Java target", "project/output configuration", "initialize", "standalone"),
      conditional("migration", "CLARIFYING", "existing test assets", "migrated tests;requirement mapping and technical validation required", "existing-tests"),
      trunk("requirements", "CLARIFYING", "clarified Markdown and evidence", "IDs;lint and semantic review;RTM draft", "topics/authoring.md", "topics/semantic-review.md"),
      trunk("requirements", "READINESS", "settled real run evidence", "gaps and readiness, not approval"),
      rule("api", "AUTHORING", "current R and T snapshots;REST contracts;authorized targets", "REST feature candidates;negative/auth/lifecycle assertions",
         "rest-not-selected", c -> c.has("rest"), List.of("rest"), "topics/auth.md", "topics/hooks-config.md", "topics/error-paths.md"),
      trunk("assertions", "DESIGNING", "approved requirements and protocol/Web decoded values", "assertion design", "topics/match.md", "topics/fuzzy.md"),
      trunk("assertions", "TECHNICAL_REVIEW", "authored scripts;approved expectations", "technical assertion audit", "topics/match.md"),
      trunk("review", "AUDITING", "canonical cases;R snapshot", "design-quality audit only", "topics/assertion-strength.md"),
      trunk("review", "TECHNICAL_REVIEW", "generated feature files", "post-authoring technical review", "topics/feature-file-review.md", "topics/assertion-strength.md"),
      trunk("coverage", "DRY_RUN", "authored scripts;current T", "declared coverage before formal execution", "topics/dimensions.md"),
      trunk("coverage", "POST_RUN", "real settled execution", "observed coverage;gaps, not synthetic coverage", "topics/dimensions.md"),
      trunk("launch", "RUNNING", "current R/T;validated final saved scripts;authorized execution policy", "repeatable Runner suite;native reports;exit code;resource cleanup"),
      conditional("mock", "AUTHORING", "explicit mock authorization;provider/mock scope", "mockOnly output;paired contract evidence kept separate from RTM", "mock-authorized"),
      conditional("rule-authoring", "AUTHORING", "approved deterministic oracle requirement;current R/T", "executable oracle, never business approval", "approved-oracle"),
      conditional("rating-setup", "DESIGNING", "actual insurance rate books/circulars/deviations/manuals", "draft rating setup with assumptions", "insurance-sources"),
      conditional("twin-authoring", "AUTHORING", "explicit state/sequence model requirement;current R/T", "model findings, never SUT conformance", "state-model"),
      conditional("link", "AUTHORING", "existing runnable suite;missing @req links", "links only;no new case design;no requirement edits between paired deltas", "runnable-suite", "missing-req-links"),
      conditional("record-to-check", "AUTHORING", "real manual Web recording;current R/T", "maintainable Web check candidate", "web", "manual-recording"),
      conditional("record-to-api", "AUTHORING", "recording with usable API traffic;current R/T", "secret references;green-only landing;not business success", "manual-recording", "api-traffic"),
      conditional("api-governance", "TECHNICAL_REVIEW", "OpenAPI;in-scope spec lint/grade/provider-mock fidelity", "optional spec quality;paired evidence separate;not case-quality audit", "openapi", "governance-in-scope"),
      conditional("scaffold-from-openapi", "INITIALIZING", "greenfield OpenAPI project", "engineering/mock bootstrap;derived requirements are drafts;R/T still required", "openapi", "greenfield"),
      rule("scaffold-from-asyncapi", "INITIALIZING", "Kafka+AsyncAPI;installed extension;real broker;greenfield", "smoke starter only;draft requirements;R/T still required",
         "asyncapi-bootstrap-prerequisites-unavailable", c -> c.has("asyncapi", "greenfield") && c.protocolAvailable("kafka"), List.of("asyncapi", "greenfield", "kafka", "extension", "real-broker")),
      rule("grpc", "AUTHORING", "proto/gRPC evidence;installed extension;available service;current R/T", "gRPC test candidates",
         "extension-or-service-unavailable", c -> c.protocolAvailable("grpc"), List.of("grpc", "extension", "service")),
      rule("kafka", "AUTHORING", "Kafka/AsyncAPI evidence;installed extension;real broker;current R/T", "Kafka test candidates",
         "extension-or-service-unavailable", c -> c.protocolAvailable("kafka"), List.of("kafka", "extension", "real-broker")),
      conditional("websocket", "AUTHORING", "WebSocket/STOMP/custom-frame requirement;current R/T", "frame tests with disclosed coverage limits", "websocket"),
      rule("app-authoring", "AUTHORING", "twin-bound playground itself is the Web SUT;current R/T", "playground-only authoring;not user-product Web tests",
         "not-playground-sut", c -> c.has("web", "playground-sut"), List.of("web", "playground-sut")),
      rule("markup", "EXCLUDED", "application-development request, outside test workflow", "no Web test authoring", "not-web-test-authoring", c -> false, List.of("application-development-only")),
      trunk("test-flow", "CLARIFYING", "explicit source inputs", "durable draft;external R gate", "topics/routing.md"),
      trunk("test-flow", "AUTHORING", "current R/T;selected approved cases", "restricted API/direct Web authoring", "topics/routing.md", "topics/execution-and-reports.md"),
      trunk("test-flow", "RUNNING", "authorized final saved scripts", "real run evidence, no fabricated success", "topics/execution-and-reports.md"),
      trunk("test-flow", "DIAGNOSING", "real failure evidence", "diagnosis, not automatic Bug", "topics/diagnosis-and-repair.md"),
      trunk("test-flow", "REPAIRING", "authorized specified script and diagnosis", "bounded repair;assertions and definitions unchanged", "topics/diagnosis-and-repair.md"),
      trunk("requirement-clarification-test", "CLARIFYING", "explicit documents;actual image delivery", "P0 questions;answered/confirmed separation;no automatic R", "topics/output-contract.md"),
      trunk("requirement-test-workbench", "DESIGNING", "verified current R snapshot", "canonical formal/candidate cases;evidence levels;unique-ID views", "topics/output-contract.md", "topics/test-suite-grouping.md", "topics/test-type-standards.md", "topics/pencil-snapshot.md"),
      trunk("prd-to-xmind-testcases", "DESIGNING", "approved PRD evidence;shared canonical cases", "module/test-point hierarchy;XMind outline, not another case truth", "references/general-testcases-standard.md", "references/testcase-structure.md", "references/xmind-outline-format.md"),
      trunk("test-case-quality-audit", "AUDITING", "canonical cases;approved evidence;read-only", "admission and evidence limits;never execution authority", "topics/audit-contract.md"),
      toolbox("regression", "REGRESSION_SCOPE"), toolbox("log", "DIAGNOSING"),
      toolbox("bug", "DIAGNOSING"), toolbox("sql", "AUXILIARY"),
      toolbox("prompt", "AUXILIARY"), toolbox("linkage", "AUXILIARY")
   );
   private static Rule toolbox(String kind, String stage) {
      String topic = switch (kind) { case "log", "bug", "sql" -> kind + "-analysis"; case "prompt" -> "prompt-testing"; default -> kind; };
      return rule("ai-test-workflow-toolbox-skill", stage, "explicit " + kind + " inputs;required evidence, library not current facts",
         "independent " + kind + " report;human review, not execution/release permission", "workflow-not-requested",
         c -> c.has(kind), List.of(kind), "topics/" + topic + ".md");
   }

   public SkillRoutePlan route(SkillRoutingContext context) {
      List<SkillRoutePlan.Entry> entries = new ArrayList<>();
      for (Rule rule : RULES) {
         boolean active = rule.active().test(context);
         entries.add(new SkillRoutePlan.Entry(rule.skill(), rule.stage(), rule.evidence(), rule.inputs(),
            rule.outputs(), active ? null : rule.exclusion(), rule.references()));
      }
      entries.sort(Comparator.comparingInt(e -> ORDER.indexOf(e.stage())));
      return new SkillRoutePlan(entries, context.has("web") ? "AUTHORING" : null);
   }
   /** A policy inventory, not an all-skills activation request. */
   public Map<String, SkillRoutePlan> routesForAllCatalogEntries() {
      Map<String, SkillRoutePlan> result = new LinkedHashMap<>();
      SkillRoutePlan inventory = route(SkillRoutingContext.empty());
      for (String name : new SkillResourceRepository().catalogNames()) {
         List<SkillRoutePlan.Entry> entries = inventory.entries().stream().filter(e -> e.skillId().equals(name)).toList();
         if (entries.isEmpty()) throw new IllegalStateException("catalog entry has no routing policy: " + name);
         result.put(name, new SkillRoutePlan(entries, null));
      }
      return java.util.Collections.unmodifiableMap(result);
   }
}
