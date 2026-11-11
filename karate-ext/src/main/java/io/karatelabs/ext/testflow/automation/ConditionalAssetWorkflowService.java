package io.karatelabs.ext.testflow.automation;

import io.karatelabs.common.Json;
import io.karatelabs.ext.testflow.automation.api.RestApiChannel;
import io.karatelabs.ext.testflow.core.ArtifactRef;
import io.karatelabs.ext.testflow.core.FlowStore;
import io.karatelabs.ext.postman.CurlImporter;
import io.karatelabs.ext.postman.PostmanCollectionNode;
import io.karatelabs.ext.postman.convert.PostmanFeatureConverter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/** Offline explicit-asset preparation. No Runner, Rule.check, service, DB, tracker, shell or network
 * is invoked here. Candidate executable sources are subordinate to current T and the existing
 * technical/formal pipeline. Model/mock preparation receipts are never ordinary RTM evidence.
 */
public final class ConditionalAssetWorkflowService {
   public AssetPreparationResult prepare(AssetWorkflowRequest request) {
      try {
         return new FlowStore(request.workspace()).withLock(() -> prepareLocked(request));
      } catch (RuntimeException e) { throw e; }
      catch (Exception e) { throw new IllegalStateException("asset preparation failed", e); }
   }

   private AssetPreparationResult prepareLocked(AssetWorkflowRequest request) {
      var workspace = request.workspace();
      // Validate the complete inventory before the first write, including mixed valid/invalid inputs.
      Map<String, IndexedAsset> inputs = new LinkedHashMap<>();
      request.assets().entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(entry ->
         inputs.put(entry.getKey(), IndexedAsset.read(workspace, entry.getValue())));
      if (request.authoringContext() != null) ApprovedAuthoring.requireCurrent(request.authoringContext());
      List<AssetPreparationResult.DerivedRequirement> drafts = new ArrayList<>();
      List<ArtifactRef> artifacts = new ArrayList<>();
      List<ArtifactRef> paired = new ArrayList<>();
      List<AuthoringResult> authored = new ArrayList<>();
      List<String> qualifiers = new ArrayList<>();
      List<String> limitations = new ArrayList<>(List.of("preparation-is-not-business-approval", "real-provider-formal-evidence-required"));
      Map<String, Object> receipts = new LinkedHashMap<>();
      for (var entry : inputs.entrySet()) {
         String kind = entry.getKey();
         IndexedAsset asset = entry.getValue();
         Map<String, Object> receipt = new LinkedHashMap<>();
         receipt.put("sourceRef", asset.path()); receipt.put("sourceDigest", asset.sha256());
         receipt.put("status", "prepared-not-executed");
         switch (kind) {
            case "openapi", "asyncapi" -> {
               Map<String, Object> contract = contract(asset);
               String versionKey = kind.equals("openapi") ? "openapi" : "asyncapi";
               if (!(contract.get(versionKey) instanceof String)) throw new IllegalArgumentException("explicit " + kind + " contract required");
               Map<String, Object> operations = ApprovedAuthoring.map(contract.get(kind.equals("openapi") ? "paths" : "channels"));
               operations.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(operation -> {
                  for (String method : ApprovedAuthoring.map(operation.getValue()).keySet().stream().sorted().toList()) {
                     if ((kind.equals("openapi") ? Set.of("get", "put", "post", "delete", "patch", "head", "options", "trace")
                        : Set.of("subscribe", "publish")).contains(method)) {
                        drafts.add(new AssetPreparationResult.DerivedRequirement(method.toUpperCase(java.util.Locale.ROOT)
                           + " " + operation.getKey(), asset.path(), asset.sha256()));
                     }
                  }
               });
               limitations.add(kind.equals("openapi") ? "openapi-bootstrap-only-derived-requirements-draft"
                  : "asyncapi-bootstrap-requires-extension-and-real-broker");
               receipt.put("businessApproval", false);
            }
            case "rule" -> {
               qualifiers.add("modelOnly");
               limitations.add("Rule.check-proves-model-not-provider");
               limitations.add("rule-oracle-requires-approved-business-source;no-rule-library-update");
            }
            case "twin" -> {
               if (!qualifiers.contains("modelOnly")) qualifiers.add("modelOnly");
               limitations.add("model-PASS-is-not-SUT-conformance;ambiguity-returns-to-R-T");
            }
            case "mock" -> {
               qualifiers.add("mockOnly");
               limitations.add("mock-green-is-not-real-provider-pass;no-service-started");
               if (request.authoringContext() != null && !Set.of("allow", "allowed", "mockOnly")
                  .contains(request.authoringContext().executionPolicy().mockPolicy())) limitations.add("mock-not-authorized-by-T");
            }
            case "governance" -> {
               contract(asset); // parse as inert, bounded data only; no remote refs resolved
               receipt.put("evidenceClass", "paired-governance-not-ordinary-RTM");
               limitations.add("paired-governance-not-executed;not-case-quality-audit");
            }
            case "migration", "link" -> {
               limitations.add("migration-requires-current-R-T-and-requirement-mapping");
               if (request.authoringContext() != null) {
                  String candidate = kind.equals("link") ? link(asset.text(), request.authoringContext()) : migrate(asset);
                  AuthoringResult result = new RestApiChannel().authorImported(request.authoringContext(), candidate);
                  authored.add(result);
                  artifacts.addAll(result.artifacts());
               } else receipt.put("blocker", "R-T-and-approved-case-mapping-required");
            }
            default -> throw new IllegalArgumentException("unsupported asset workflow");
         }
         receipts.put(kind, receipt);
      }
      if (drafts.size() > 1000) throw new IllegalArgumentException("too many derived requirement drafts");
      // All receipts are preparation sidecars; no approval, canonical definition, rule DB, or RTM write.
      Map<String, Object> value = new LinkedHashMap<>();
      value.put("schema", "karate-test-flow-asset-preparation/v1");
      value.put("businessApproved", false); value.put("inputs", receipts);
      value.put("derivedRequirements", drafts.stream().map(d -> Map.of("status", "draft", "description", d.description(),
         "sourceRef", d.sourceRef(), "sourceDigest", d.sourceDigest())).toList());
      value.put("evidenceQualifiers", qualifiers); value.put("limitations", limitations);
      artifacts.add(workspace.replaceAtomic("automation/preparation/assets.json", Json.toBytes(value)));
      if (receipts.containsKey("governance")) {
         ArtifactRef governance = workspace.replaceAtomic("automation/governance/preparation.json",
            Json.toBytes(Map.of("schema", "karate-test-flow-paired-governance-preparation/v1",
               "ordinaryRtmEvidence", false, "executed", false, "input", receipts.get("governance"))));
         paired.add(governance); artifacts.add(governance);
      }
      ConditionalAuthoringService.publish(workspace, authored);
      return new AssetPreparationResult(drafts, artifacts, authored, qualifiers, paired, limitations);
   }

   private static Map<String, Object> contract(IndexedAsset asset) {
      LoaderOptions options = new LoaderOptions();
      options.setAllowDuplicateKeys(false); options.setMaxAliasesForCollections(20);
      options.setCodePointLimit(1_048_576); options.setNestingDepthLimit(30);
      Object value = new Yaml(new SafeConstructor(options)).load(asset.text());
      if (!(value instanceof Map<?, ?>)) throw new IllegalArgumentException("contract object required");
      return ApprovedAuthoring.map(value);
   }

   private static String link(String source, AuthoringContext context) {
      // No mapping guesses between multiple scenarios or paired deltas. Existing links are never rewritten.
      if (source.contains("@req=")) return source;
      var marker = java.util.regex.Pattern.compile("(?m)^([ \\t]*)Scenario:").matcher(source);
      if (!marker.find()) throw new IllegalArgumentException("link requires one runnable scenario");
      int start = marker.start();
      if (marker.find() || source.contains("Scenario Outline:")) throw new IllegalArgumentException("link requires explicit per-scenario mapping");
      StringBuilder links = new StringBuilder();
      for (String criterion : context.testCase().metadataStrings("requirementCriteria")) {
         if (!criterion.matches("[A-Za-z0-9][A-Za-z0-9._-]*/[A-Za-z0-9][A-Za-z0-9._:-]*"))
            throw new SecurityException("link requires approved leaf criteria");
         links.append("  @req=").append(criterion).append('\n');
      }
      return source.substring(0, start) + links + source.substring(start);
   }

   private static String migrate(IndexedAsset asset) {
      String text = asset.text().stripLeading();
      if (text.startsWith("Feature:") || text.startsWith("@")) return text;
      PostmanCollectionNode node;
      if (text.startsWith("curl ")) node = CurlImporter.b(text);
      else if (text.startsWith("{")) {
         Map<String, Object> value = ApprovedAuthoring.map(Json.parseStrict(text));
         if (!value.containsKey("item")) throw new IllegalArgumentException("unsupported migration input; HAR/REST-assured need explicit converted feature mapping");
         node = new PostmanCollectionNode(null, Json.of(value));
      } else throw new IllegalArgumentException("unsupported migration input; provide a converted feature or Postman/curl asset");
      var result = PostmanFeatureConverter.a(node, PostmanFeatureConverter.MigrationOptions.a("migrated"));
      if (!result.e().isEmpty()) throw new IllegalArgumentException("migration contains unsupported requests");
      return result.b();
   }
}
