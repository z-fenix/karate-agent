package io.karatelabs.ext.testflow.design;

import io.karatelabs.ext.testflow.core.ValidationIssue;
import java.io.InputStream;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class CanonicalCaseValidatorTest {

   private final CanonicalCaseValidator validator = new CanonicalCaseValidator();

   @Test
   public void rejectsFormalCaseWithGapOrMissingObservableExpectation() {
      ObjectNode cases = CanonicalCaseFixtures.oneFormalCase();
      ObjectNode first = CanonicalCaseFixtures.caseAt(cases, 0);
      first.put("expectedResult", "").put("gap", "unknown threshold");

      List<String> codes = codes(new CanonicalCaseValidator().validate(cases));

      assertTrue(codes.toString(), codes.contains("expectedResult.required"));
      assertTrue(codes.toString(), codes.contains("formal.gap.forbidden"));
   }

   @Test
   public void requiresEvidenceAndPriorityRationaleButNotFinancialP0ByDefault() {
      ObjectNode cases = CanonicalCaseFixtures.oneFormalCase();
      ObjectNode first = CanonicalCaseFixtures.caseAt(cases, 0);
      first.put("caseId", "PAY-001").put("priority", "P1");
      CanonicalCaseFixtures.metadataAt(cases, 0)
         .put("priorityRationale", "single-user inconvenience; no blocking scope");

      assertEquals(List.of(), new CanonicalCaseValidator().validate(cases));

      CanonicalCaseFixtures.metadataAt(cases, 0).remove("sourceCitations");
      assertTrue(codes(new CanonicalCaseValidator().validate(cases))
         .contains("sourceCitations.required"));
   }

   @Test
   public void rejectsDuplicateCaseIdsGloballyAcrossFormalAndCandidateCases() {
      ObjectNode cases = CanonicalCaseFixtures.oneFormalCase();
      ArrayNode array = (ArrayNode) cases.get("cases");
      ObjectNode candidate = CanonicalCaseFixtures.candidateCase("PAY-001");
      array.add(candidate);

      List<String> codes = codes(validator.validate(cases));

      assertTrue(codes.toString(), codes.contains("caseId.duplicate"));
   }

   @Test
   public void acceptsExactlyTheFourExecutionResultValues() {
      for (String value : List.of("未执行", "通过", "不通过", "待定")) {
         ObjectNode cases = CanonicalCaseFixtures.oneFormalCase();
         CanonicalCaseFixtures.caseAt(cases, 0).put("executionResult", value);
         assertEquals(value, List.of(), validator.validate(cases));
      }

      ObjectNode invalid = CanonicalCaseFixtures.oneFormalCase();
      CanonicalCaseFixtures.caseAt(invalid, 0).put("executionResult", "PASS");
      assertTrue(codes(validator.validate(invalid)).contains("executionResult.value"));

      ObjectNode missing = CanonicalCaseFixtures.oneFormalCase();
      CanonicalCaseFixtures.caseAt(missing, 0).remove("executionResult");
      assertTrue(codes(validator.validate(missing)).contains("executionResult.required"));
   }

   @Test
   public void acceptsExactlyTheFiveCaseTypes() {
      for (String value : List.of("functional", "api", "performance", "ui", "unclassified")) {
         ObjectNode cases = CanonicalCaseFixtures.oneFormalCase();
         CanonicalCaseFixtures.metadataAt(cases, 0).put("caseType", value);
         assertEquals(value, List.of(), validator.validate(cases));
      }

      ObjectNode invalid = CanonicalCaseFixtures.oneFormalCase();
      CanonicalCaseFixtures.metadataAt(invalid, 0).put("caseType", "security");
      assertTrue(codes(validator.validate(invalid)).contains("caseType.value"));
   }

   @Test
   public void normalizesLegacyTenAndElevenColumnInputsToEightCanonicalFields() {
      for (int columnCount : List.of(8, 10, 11)) {
         ObjectNode legacy = CanonicalCaseFixtures.legacyCandidateDocument(columnCount);
         List<CanonicalCase> cases = validator.read(legacy);

         assertEquals(insert(columnCount), 1, cases.size());
         CanonicalCase value = cases.get(0);
         assertEquals("PAY-001", value.caseId());
         assertEquals("订单", value.module());
         assertEquals("创建订单", value.title());
         assertEquals("已登录", value.preconditions());
         assertEquals("1. 提交订单", value.steps());
         assertEquals("1. 返回可观察结果", value.expectedResult());
         assertEquals("P1", value.priority());
         assertEquals("未执行", value.executionResult());
         assertEquals("candidate", value.caseSet());
         assertEquals("等待产品确认阈值", value.gap());
      }

      ObjectNode nine = CanonicalCaseFixtures.legacyCaseDocument(9);
      assertTrue(codes(validator.validate(nine)).contains("legacy.columns.invalid"));
   }

   @Test
   public void legacyFormalRowsFailClosedUntilExplicitlyImportedAsCandidate() {
      ObjectNode formal = CanonicalCaseFixtures.legacyCaseDocument(8);

      List<String> codes = codes(validator.validate(formal));
      assertTrue(codes.toString(), codes.contains("requirementCriteria.required"));
      assertTrue(codes.toString(), codes.contains("sourceCitations.required"));
      assertTrue(codes.toString(), codes.contains("sourceVersions.required"));
      assertTrue(codes.toString(), codes.contains("changeIds.required"));
      assertTrue(codes.toString(), codes.contains("oracle.required"));
      assertTrue(codes.toString(), codes.contains("evidencePlan.required"));
      assertThrows(IllegalArgumentException.class, () -> validator.read(formal));

      ObjectNode normalized = validator.normalizeLegacy(formal);
      assertEquals(new LinkedHashSet<>(CanonicalCaseValidator.METADATA_KEYS),
         keys(CanonicalCaseFixtures.caseAt(normalized, 0).get("metadata")));
      assertTrue(codes(validator.validate(normalized)).contains("sourceCitations.required"));
   }

   @Test
   public void legacyCandidateRoundTripsWithExactMetadataKeys() {
      ObjectNode legacy = CanonicalCaseFixtures.legacyCandidateDocument(8);
      ObjectNode normalized = validator.normalizeLegacy(legacy);

      assertEquals(List.of(), validator.validate(normalized));
      List<CanonicalCase> fromLegacy = validator.read(legacy);
      List<CanonicalCase> fromNormalized = validator.read(normalized);
      assertEquals(fromLegacy, fromNormalized);
      assertEquals(1, fromLegacy.size());
      assertEquals(new LinkedHashSet<>(CanonicalCaseValidator.METADATA_KEYS),
         keys(CanonicalCaseFixtures.caseAt(normalized, 0).get("metadata")));
      assertEquals(new LinkedHashSet<>(CanonicalCaseValidator.METADATA_KEYS),
         new LinkedHashSet<>(fromLegacy.get(0).metadata().keySet()));
   }

   @Test
   public void legacyTenAndElevenColumnExtrasSurviveNormalizationAndRead() {
      for (int columnCount : List.of(10, 11)) {
         ObjectNode legacy = CanonicalCaseFixtures.legacyCandidateDocument(columnCount);
         ObjectNode normalized = validator.normalizeLegacy(legacy);

         ArrayNode analysis = (ArrayNode) normalized.get("analysis");
         assertEquals(insert(columnCount), columnCount - 8, analysis.size());
         for (int index = 0; index < analysis.size(); index++) {
            JsonNode row = analysis.get(index);
            assertEquals(Set.of("sheet", "row", "column", "value"), keys(row));
            assertEquals("", row.get("sheet").asText());
            assertEquals(1, row.get("row").asInt());
            assertEquals("附加列" + (index + 1), row.get("column").asText());
            assertEquals("legacy-" + (8 + index), row.get("value").asText());
         }
         assertEquals(List.of(), validator.validate(normalized));
         assertEquals(validator.read(legacy), validator.read(normalized));
      }
   }

   @Test
   public void legacySheetExtrasPreserveSheetNameAndSourceRow() {
      ObjectNode legacy = CanonicalCaseFixtures.legacySheetDocument("候选用例", 10, true);
      ObjectNode normalized = validator.normalizeLegacy(legacy);

      ArrayNode analysis = (ArrayNode) normalized.get("analysis");
      assertEquals(2, analysis.size());
      assertEquals("候选用例", analysis.get(0).get("sheet").asText());
      assertEquals(1, analysis.get(0).get("row").asInt());
      assertEquals("附加列1", analysis.get(0).get("column").asText());
      assertEquals(List.of(), validator.validate(normalized));
      assertEquals("candidate", validator.read(normalized).get(0).caseSet());
   }

   @Test
   public void sheetsNamedCandidateInferCandidateAndRequireGap() {
      ObjectNode missingGap = CanonicalCaseFixtures.legacySheetDocument("候选用例", 8, false);
      assertTrue(codes(validator.validate(missingGap)).contains("candidate.gap.required"));

      ObjectNode withGap = CanonicalCaseFixtures.legacySheetDocument("candidate cases", 8, true);
      assertEquals(List.of(), validator.validate(withGap));
      assertEquals("candidate", validator.read(withGap).get(0).caseSet());

      ObjectNode formalDocumentDefault =
         CanonicalCaseFixtures.legacySheetDocument("候选用例", 8, false);
      formalDocumentDefault.put("case_set", "formal");
      assertTrue(codes(validator.validate(formalDocumentDefault))
         .contains("candidate.gap.required"));
   }

   @Test
   public void legacyNonTextGapAndCaseSetAreRejectedInsteadOfDefaulted() {
      ObjectNode nonTextGap = CanonicalCaseFixtures.legacyCandidateDocument(8);
      CanonicalCaseFixtures.row(nonTextGap, 0).putArray("gap");
      assertTrue(codes(validator.validate(nonTextGap)).contains("legacy.gap.type"));

      ObjectNode nonTextRowCaseSet = CanonicalCaseFixtures.legacyCandidateDocument(8);
      CanonicalCaseFixtures.row(nonTextRowCaseSet, 0).put("case_set", 7);
      assertTrue(codes(validator.validate(nonTextRowCaseSet))
         .contains("legacy.case_set.type"));

      ObjectNode nonTextDocumentCaseSet = CanonicalCaseFixtures.legacyCandidateDocument(8);
      nonTextDocumentCaseSet.put("case_set", 7);
      assertTrue(codes(validator.validate(nonTextDocumentCaseSet))
         .contains("legacy.case_set.type"));
   }

   @Test
   public void sourceCitationsRequireRuleAndExplicitNoneChangeMarker() {
      ObjectNode noRule = CanonicalCaseFixtures.oneFormalCase();
      CanonicalCaseFixtures.citationAt(noRule, 0).remove("rule");
      assertTrue(codes(validator.validate(noRule)).contains("sourceCitation.rule.required"));

      ObjectNode arbitrarySentinel = CanonicalCaseFixtures.oneFormalCase();
      CanonicalCaseFixtures.citationAt(arbitrarySentinel, 0).put("changeId", "none");
      CanonicalCaseFixtures.metadataAt(arbitrarySentinel, 0)
         .putArray("changeIds").add("none");
      assertTrue(codes(validator.validate(arbitrarySentinel))
         .contains("sourceCitation.changeId.marker"));

      ObjectNode explicitNone = CanonicalCaseFixtures.oneFormalCase();
      CanonicalCaseFixtures.citationAt(explicitNone, 0).put("changeId", "NONE");
      CanonicalCaseFixtures.metadataAt(explicitNone, 0)
         .putArray("changeIds").add("NONE");
      assertEquals(List.of(), validator.validate(explicitNone));
   }

   @Test
   public void conflictingEvidenceLevelsFailAndNeverDiluteL0() {
      ObjectNode conflict = CanonicalCaseFixtures.legacyCaseDocument(8);
      conflict.putObject("input_quality").put("level", "L0");
      conflict.put("evidenceLevel", "L2");

      List<String> codes = codes(validator.validate(conflict));
      assertTrue(codes.toString(), codes.contains("evidenceLevel.conflict"));
      assertTrue(codes.toString(), codes.contains("evidenceLevel.L0.formal.forbidden"));

      ObjectNode same = CanonicalCaseFixtures.legacyCaseDocument(8);
      same.putObject("input_quality").put("level", "L1");
      same.put("evidenceLevel", "L1");
      assertFalse(codes(validator.validate(same)).contains("evidenceLevel.conflict"));
   }

   @Test
   public void analysisChannelIsValidatedAndIsTheOnlyAllowedExtension() {
      ObjectNode withAnalysis = CanonicalCaseFixtures.oneFormalCase();
      withAnalysis.putArray("analysis");
      assertEquals(List.of(), validator.validate(withAnalysis));

      ObjectNode unknownAnalysisField = CanonicalCaseFixtures.oneFormalCase();
      ObjectNode row = unknownAnalysisField.putArray("analysis").addObject();
      row.put("sheet", "用例");
      row.put("row", 1);
      row.put("column", "备注");
      row.put("value", "保留");
      row.put("extra", "nope");
      assertTrue(codes(validator.validate(unknownAnalysisField))
         .contains("analysis.unknown-field"));

      ObjectNode badAnalysis = CanonicalCaseFixtures.oneFormalCase();
      badAnalysis.put("analysis", "not-an-array");
      assertTrue(codes(validator.validate(badAnalysis)).contains("analysis.type"));
   }

   @Test
   public void candidateCasesRequireANonemptyGap() {
      ObjectNode candidate = CanonicalCaseFixtures.document(
         CanonicalCaseFixtures.candidateCase("PAY-001"));
      assertEquals(List.of(), validator.validate(candidate));

      CanonicalCaseFixtures.caseAt(candidate, 0).remove("gap");
      assertTrue(codes(validator.validate(candidate)).contains("candidate.gap.required"));

      CanonicalCaseFixtures.caseAt(candidate, 0).put("gap", "   ");
      assertTrue(codes(validator.validate(candidate)).contains("candidate.gap.required"));
   }

   @Test
   public void sourceCitationsRequireVersionSectionAndChangeId() {
      for (String field : List.of("version", "section", "changeId")) {
         ObjectNode cases = CanonicalCaseFixtures.oneFormalCase();
         CanonicalCaseFixtures.citationAt(cases, 0).remove(field);
         assertTrue(field, codes(validator.validate(cases))
            .contains("sourceCitation." + field + ".required"));
      }

      ObjectNode noVersions = CanonicalCaseFixtures.oneFormalCase();
      CanonicalCaseFixtures.metadataAt(noVersions, 0).remove("sourceVersions");
      assertTrue(codes(validator.validate(noVersions)).contains("sourceVersions.required"));

      ObjectNode noChanges = CanonicalCaseFixtures.oneFormalCase();
      CanonicalCaseFixtures.metadataAt(noChanges, 0).remove("changeIds");
      assertTrue(codes(validator.validate(noChanges)).contains("changeIds.required"));

      ObjectNode unlisted = CanonicalCaseFixtures.oneFormalCase();
      CanonicalCaseFixtures.citationAt(unlisted, 0).put("version", "v9.9");
      assertTrue(codes(validator.validate(unlisted)).contains("sourceVersions.missing"));
   }

   @Test
   public void rejectsUnknownTopLevelCaseAndMetadataFields() {
      ObjectNode topLevel = CanonicalCaseFixtures.oneFormalCase();
      topLevel.put("unexpected", true);
      assertTrue(codes(validator.validate(topLevel)).contains("contract.unknown-field"));

      ObjectNode caseField = CanonicalCaseFixtures.oneFormalCase();
      CanonicalCaseFixtures.caseAt(caseField, 0).put("unexpected", true);
      assertTrue(codes(validator.validate(caseField)).contains("case.unknown-field"));

      ObjectNode metadataField = CanonicalCaseFixtures.oneFormalCase();
      CanonicalCaseFixtures.metadataAt(metadataField, 0).put("unexpected", true);
      assertTrue(codes(validator.validate(metadataField)).contains("metadata.unknown-field"));
   }

   @Test
   public void rejectsNonContiguousExportedIdsButAllowsIndependentPrefixes() {
      ObjectNode gap = CanonicalCaseFixtures.document(
         CanonicalCaseFixtures.formalCase("PAY-001", "P1"),
         CanonicalCaseFixtures.formalCase("PAY-003", "P1"));
      assertTrue(codes(validator.validate(gap)).contains("caseId.contiguous"));

      ObjectNode contiguous = CanonicalCaseFixtures.document(
         CanonicalCaseFixtures.formalCase("PAY-001", "P1"),
         CanonicalCaseFixtures.formalCase("PAY-002", "P1"));
      assertEquals(List.of(), validator.validate(contiguous));

      ObjectNode prefixes = CanonicalCaseFixtures.document(
         CanonicalCaseFixtures.formalCase("PAY-001", "P1"),
         CanonicalCaseFixtures.formalCase("REF-001", "P1"));
      assertEquals(List.of(), validator.validate(prefixes));
   }

   @Test
   public void rejectsHistoricalVersionDuplicatesAndHistoricalOnlyFormalEvidence() {
      ObjectNode cases = CanonicalCaseFixtures.oneFormalCase();
      ObjectNode metadata = CanonicalCaseFixtures.metadataAt(cases, 0);
      ArrayNode citations = (ArrayNode) metadata.get("sourceCitations");
      citations.add(CanonicalCaseFixtures.citation(
         "docs/prd.md", "v1.1", "9.3 创建订单", "CHG-000", false));
      ((ArrayNode) metadata.get("sourceVersions")).add("v1.1");
      ((ArrayNode) metadata.get("changeIds")).add("CHG-000");

      assertTrue(codes(validator.validate(cases)).contains("sourceCitation.historical.duplicate"));

      ObjectNode historicalOnly = CanonicalCaseFixtures.oneFormalCase();
      CanonicalCaseFixtures.citationAt(historicalOnly, 0).put("effective", false);
      assertTrue(codes(validator.validate(historicalOnly))
         .contains("sourceCitation.effective.required"));
   }

   @Test
   public void rejectsAutomationEnumsOutsideTheSpec() {
      ObjectNode candidate = CanonicalCaseFixtures.oneFormalCase();
      automation(candidate).put("candidate", "maybe");
      assertTrue(codes(validator.validate(candidate)).contains("automation.candidate.value"));

      ObjectNode layer = CanonicalCaseFixtures.oneFormalCase();
      automation(layer).put("layer", "mobile");
      assertTrue(codes(validator.validate(layer)).contains("automation.layer.value"));

      ObjectNode status = CanonicalCaseFixtures.oneFormalCase();
      automation(status).put("status", "passed");
      assertTrue(codes(validator.validate(status)).contains("automation.status.value"));

      ObjectNode yesWithoutLayer = CanonicalCaseFixtures.oneFormalCase();
      automation(yesWithoutLayer).put("candidate", "yes").put("layer", "none");
      assertTrue(codes(validator.validate(yesWithoutLayer))
         .contains("automation.layer.required"));

      ObjectNode verifiedWithoutEvidence = CanonicalCaseFixtures.oneFormalCase();
      ObjectNode automation = automation(verifiedWithoutEvidence);
      automation.put("candidate", "yes").put("layer", "api").put("status", "verified")
         .put("reason", "stable API contract").put("script_ref", "").put("evidence_ref", "");
      List<String> codes = codes(validator.validate(verifiedWithoutEvidence));
      assertTrue(codes.toString(), codes.contains("automation.script_ref.required"));
      assertTrue(codes.toString(), codes.contains("automation.evidence_ref.required"));

      ObjectNode eligible = CanonicalCaseFixtures.oneFormalCase();
      ObjectNode eligibleAutomation = automation(eligible);
      eligibleAutomation.put("candidate", "yes").put("layer", "api")
         .put("status", "not_implemented").put("reason", "stable API contract");
      assertEquals(List.of(), validator.validate(eligible));
   }

   @Test
   public void l0ProducesNoFormalCasesWhileL1CandidatesKeepTheirGap() {
      ObjectNode l0 = CanonicalCaseFixtures.oneFormalCase();
      l0.put("evidenceLevel", "L0");
      assertTrue(codes(validator.validate(l0)).contains("evidenceLevel.L0.formal.forbidden"));

      ObjectNode l1Candidate = CanonicalCaseFixtures.document(
         CanonicalCaseFixtures.candidateCase("PAY-001"));
      l1Candidate.put("evidenceLevel", "L1");
      assertEquals(List.of(), validator.validate(l1Candidate));

      CanonicalCaseFixtures.caseAt(l1Candidate, 0).put("gap", "");
      assertTrue(codes(validator.validate(l1Candidate)).contains("candidate.gap.required"));
   }

   @Test
   public void readFailsClosedAndReturnsImmutableDeterministicModelData() {
      ObjectNode invalid = CanonicalCaseFixtures.oneFormalCase();
      CanonicalCaseFixtures.caseAt(invalid, 0).put("expectedResult", "");
      IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
         () -> validator.read(invalid));
      assertTrue(failure.getMessage(), failure.getMessage().contains("expectedResult.required"));

      ObjectNode valid = CanonicalCaseFixtures.oneFormalCase();
      List<CanonicalCase> first = validator.read(valid);
      List<CanonicalCase> second = validator.read(valid);
      assertEquals(first, second);
      assertEquals(validator.validate(valid), validator.validate(valid));

      CanonicalCase value = first.get(0);
      assertThrows(UnsupportedOperationException.class,
         () -> value.metadata().put("caseType", "ui"));
      @SuppressWarnings("unchecked")
      List<Object> criteria = (List<Object>) value.metadata().get("requirementCriteria");
      assertThrows(UnsupportedOperationException.class, () -> criteria.add("REQ-999"));
      assertFalse(value.metadata().isEmpty());
   }

   @Test
   public void formalCasesRequireOracleEvidencePlanAndRationale() {
      ObjectNode noOracle = CanonicalCaseFixtures.oneFormalCase();
      CanonicalCaseFixtures.metadataAt(noOracle, 0).put("oracle", "");
      assertTrue(codes(validator.validate(noOracle)).contains("oracle.required"));

      ObjectNode noEvidence = CanonicalCaseFixtures.oneFormalCase();
      CanonicalCaseFixtures.metadataAt(noEvidence, 0).putArray("evidencePlan");
      assertTrue(codes(validator.validate(noEvidence)).contains("evidencePlan.required"));

      ObjectNode noRationale = CanonicalCaseFixtures.oneFormalCase();
      CanonicalCaseFixtures.metadataAt(noRationale, 0).put("priorityRationale", " ");
      assertTrue(codes(validator.validate(noRationale)).contains("priorityRationale.required"));

      ObjectNode pendingFormal = CanonicalCaseFixtures.oneFormalCase();
      CanonicalCaseFixtures.caseAt(pendingFormal, 0).put("priority", "待确认");
      assertTrue(codes(validator.validate(pendingFormal)).contains("formal.priority.forbidden"));
   }

   @Test
   public void shippedSchemaUsesTheExactMetadataKeysAndAutomationEnums() throws Exception {
      JsonNode schema;
      try (InputStream input = getClass().getResourceAsStream(
            "/META-INF/karate/test-flow/canonical-case.schema.json")) {
         assertNotNull(input);
         schema = JsonMapper.builder().build().readTree(input);
      }

      assertEquals(List.of("用例 ID", "所属模块", "用例标题", "前置条件", "测试步骤",
         "预期结果", "优先级", "执行结果"), CanonicalCaseValidator.EXTERNAL_COLUMNS);
      Set<String> metadataKeys = new LinkedHashSet<>();
      for (JsonNode key : schema.get("$defs").get("metadata").get("required").values()) {
         metadataKeys.add(key.asText());
      }
      assertEquals(new LinkedHashSet<>(CanonicalCaseValidator.METADATA_KEYS), metadataKeys);

      JsonNode automation = schema.get("$defs").get("automation").get("properties");
      assertEquals(CanonicalCaseValidator.AUTOMATION_CANDIDATES,
         enumValues(automation.get("candidate")));
      assertEquals(CanonicalCaseValidator.AUTOMATION_LAYERS,
         enumValues(automation.get("layer")));
      assertEquals(CanonicalCaseValidator.AUTOMATION_STATUSES,
         enumValues(automation.get("status")));
      assertEquals(CanonicalCaseValidator.CASE_TYPES,
         enumValues(schema.get("$defs").get("metadata").get("properties").get("caseType")));
      assertEquals(CanonicalCaseValidator.EXECUTION_RESULTS,
         enumValues(schema.get("$defs").get("case").get("properties").get("executionResult")));
      assertTrue(arrayValues(schema.get("$defs").get("sourceCitation").get("required"))
         .contains("rule"));
      assertEquals(Set.of("sheet", "row", "column", "value"),
         arrayValues(schema.get("$defs").get("analysisRow").get("required")));
      assertTrue(schema.get("properties").has("analysis"));
   }

   public static List<String> codes(List<ValidationIssue> issues) {
      return issues.stream().map(ValidationIssue::code).collect(Collectors.toList());
   }

   private static Set<String> keys(JsonNode node) {
      Set<String> values = new LinkedHashSet<>();
      for (String field : node.propertyNames()) {
         values.add(field);
      }
      return values;
   }

   private static Set<String> arrayValues(JsonNode array) {
      Set<String> values = new LinkedHashSet<>();
      for (JsonNode value : array.values()) {
         values.add(value.asText());
      }
      return values;
   }

   private static Set<String> enumValues(JsonNode property) {
      Set<String> values = new LinkedHashSet<>();
      for (JsonNode value : property.get("enum").values()) {
         values.add(value.asText());
      }
      return values;
   }

   private static ObjectNode automation(ObjectNode document) {
      return (ObjectNode) CanonicalCaseFixtures.metadataAt(document, 0).get("automation");
   }

   private static String insert(int columnCount) {
      return "legacy columns=" + columnCount;
   }
}
