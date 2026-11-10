package io.karatelabs.ext.testflow.clarification;

import io.karatelabs.common.Json;
import io.karatelabs.ext.testflow.core.Workspace;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class ResolutionServiceTest {

   @Rule
   public TemporaryFolder temp = new TemporaryFolder();

   @Test
   public void closedHistoricalP0KeepsOriginalAnswerAndBasis() {
      ResolutionService resolutions = new ResolutionService(
         ClarificationReport.from(ClarificationFixtures.openP0()));

      ClarificationReport resolved = resolutions.resolve(
         ResolutionRequest.confirm("Q001", "主管可删除", "产品纪要 C-017", "tester"));

      assertEquals("Q001", resolved.question("Q001").id());
      assertEquals("主管可删除", resolved.question("Q001").productAnswer());
      assertEquals("非阻断", resolved.question("Q001").blockingStatus());
      assertEquals("产品纪要 C-017", resolved.question("Q001").basis());
      assertEquals("confirmed", resolved.question("Q001").resolutionStatus());
      assertEquals("tester", resolved.question("Q001").actor());
   }

   @Test
   public void confirmingTheLastP0RecomputesAdmissionButIsNotAnApproval() {
      ResolutionService resolutions = new ResolutionService(
         ClarificationReport.from(ClarificationFixtures.p0WithAnswer("answered", "")));

      ClarificationReport resolved = resolutions.resolve(ResolutionRequest.confirm(
         "Q001", "产品答复：只有主管可以删除", "产品纪要 C-017", "tester"));
      Map<String, Object> admission = (Map<String, Object>) resolved.value().get("admission");
      assertEquals(false, admission.get("has_p0_blocking"));
      assertEquals(true, admission.get("can_generate_test_cases"));
      assertEquals("可开测", admission.get("result"));
      assertEquals("无未解决风险", admission.get("largest_risk"));
      assertFalse(resolved.markdown().contains("P0 未确认"));
      assertTrue(resolved.markdown().contains("| 当前最大风险 | 无未解决风险 |"));
      assertFalse(resolved.value().containsKey("approval"));
      assertFalse(resolved.value().containsKey("approvals"));
   }

   @Test
   public void confirmingP0RecomputesLargestRiskFromRemainingP1() {
      ResolutionService resolutions = new ResolutionService(
         ClarificationReport.from(ClarificationFixtures.p0WithAnswer("answered", "")));

      ClarificationReport resolved = resolutions.resolve(List.of(
         ResolutionRequest.confirm("Q001", "产品答复：只有主管可以删除", "产品纪要 C-017", "tester"),
         ResolutionRequest.followUp("异常", "删除失败时是否保留原订单状态？", "订单详情", "P1", "tester")));

      Map<String, Object> admission = (Map<String, Object>) resolved.value().get("admission");
      String largestRisk = String.valueOf(admission.get("largest_risk"));
      assertEquals("可开测", admission.get("result"));
      assertTrue(largestRisk, largestRisk.startsWith("P1 风险未确认："));
      assertTrue(largestRisk, largestRisk.contains("删除失败时是否保留原订单状态？"));
      assertTrue(resolved.markdown().contains(largestRisk));
      assertFalse(resolved.markdown().contains("P0 未确认"));
   }

   @Test
   public void confirmingP0DoesNotAutoUpgradeUnopenableAdmissionButRefreshesRisk() {
      ResolutionService resolutions = new ResolutionService(
         ClarificationReport.from(ClarificationFixtures.openP0()));

      ClarificationReport resolved = resolutions.resolve(
         ResolutionRequest.confirm("Q001", "主管可删除", "产品纪要 C-017", "tester"));

      Map<String, Object> admission = (Map<String, Object>) resolved.value().get("admission");
      assertEquals("不可开测", admission.get("result"));
      assertEquals(false, admission.get("can_generate_test_cases"));
      assertEquals(false, admission.get("has_p0_blocking"));
      assertEquals("需求目标或流程仍需重新确认", admission.get("largest_risk"));
      assertFalse(resolved.markdown().contains("P0 未确认"));
      assertTrue(resolved.markdown().contains("需求目标或流程仍需重新确认"));
   }

   @Test
   public void answeredButUnconfirmedP0IsNotRepeatedButStaysBlockingAndAuditable() {
      ClarificationReport report = ClarificationReport.from(
         ClarificationFixtures.p0WithAnswer("answered", ""));

      String markdown = report.markdown();

      assertFalse(markdown.contains("删除订单是否只有主管可以操作？"));
      assertTrue(markdown.contains("| P0 阻断 | 1 |"));
      assertEquals("产品答复：只有主管可以删除", report.question("Q001").productAnswer());
      assertEquals("answered", report.question("Q001").resolutionStatus());
      assertEquals("删除订单是否只有主管可以操作？", report.question("Q001").question());
   }

   @Test
   public void actionableProductQuestionsExcludeClosedHistoryButKeepItAuditable() {
      ResolutionService resolutions = new ResolutionService(
         ClarificationReport.from(ClarificationFixtures.openP0()));

      ClarificationReport resolved = resolutions.resolve(List.of(
         ResolutionRequest.confirm("Q001", "主管可删除", "产品纪要 C-017", "tester"),
         ResolutionRequest.followUp("异常", "删除失败时是否保留原订单状态？", "订单详情", "P1", "tester")));

      String markdown = resolved.markdown();
      assertFalse(markdown.contains("删除订单是否只有主管可以操作？"));
      assertTrue(markdown.contains("删除失败时是否保留原订单状态？"));
      assertEquals(2, resolved.questions().size());
      assertEquals("Q001", resolved.question("Q001").id());
      assertEquals("主管可删除", resolved.question("Q001").productAnswer());
      assertEquals("产品纪要 C-017", resolved.question("Q001").basis());
      assertEquals("删除订单是否只有主管可以操作？", resolved.question("Q001").question());
   }

   @Test
   public void answeredP0RemainsBlockingAndCannotGenerateTestCases() {
      ResolutionService resolutions = new ResolutionService(
         ClarificationReport.from(ClarificationFixtures.openP0()));

      ClarificationReport resolved = resolutions.resolve(
         ResolutionRequest.answer("Q001", "产品答复：只有主管可以删除", "tester"));

      Map<String, Object> admission = (Map<String, Object>) resolved.value().get("admission");
      assertEquals("answered", resolved.question("Q001").resolutionStatus());
      assertEquals("产品答复：只有主管可以删除", resolved.question("Q001").productAnswer());
      assertEquals("⛔ BLOCKING", resolved.question("Q001").blockingStatus());
      assertEquals(true, admission.get("has_p0_blocking"));
      assertEquals(false, admission.get("can_generate_test_cases"));
      assertEquals("不可开测", admission.get("result"));
   }

   @Test
   public void aConfirmedQuestionCannotBeDowngradedToAnswered() {
      ResolutionService resolutions = new ResolutionService(
         ClarificationReport.from(ClarificationFixtures.confirmedP0()));

      expectIllegalArgument(() -> resolutions.resolve(
         ResolutionRequest.answer("Q001", "主管可删除", "tester")), "confirmed");
   }

   @Test
   public void confirmationRequiresBasisActorAndAnUnchangedRawAnswer() {
      ClarificationReport base = ClarificationReport.from(ClarificationFixtures.openP0());

      expectIllegalArgument(() -> new ResolutionService(base)
         .resolve(ResolutionRequest.confirm("Q001", "主管可删除", "", "tester")), "basis");
      expectIllegalArgument(() -> new ResolutionService(base)
         .resolve(ResolutionRequest.confirm("Q001", "主管可删除", "产品纪要 C-017", "")), "actor");

      Map<String, Object> answered = ClarificationFixtures.p0WithAnswer("answered", "");
      ((Map<String, Object>) ((List<?>) answered.get("questions")).get(0))
         .put("product_answer", "原始答复");
      expectIllegalArgument(() -> new ResolutionService(ClarificationReport.from(answered))
         .resolve(ResolutionRequest.confirm("Q001", "被改写的答复", "产品纪要 C-017", "tester")),
         "raw product answer");
   }

   @Test
   public void followUpQuestionsUseContinuousIdsAndArePersistedAsOpenQuestions() {
      ResolutionService resolutions = new ResolutionService(
         ClarificationReport.from(ClarificationFixtures.withBulkQuestions(2)));
      String before = resolutions.report().digest();

      ClarificationReport resolved = resolutions.resolve(ResolutionRequest.followUp(
         "异常", "删除失败时是否保留原订单状态？", "订单详情", "P1", "tester"));

      assertEquals("Q003", resolved.question("Q003").id());
      assertEquals("open", resolved.question("Q003").resolutionStatus());
      assertEquals("", resolved.question("Q003").productAnswer());
      assertEquals("非阻断", resolved.question("Q003").blockingStatus());
      assertNotEquals(before, resolved.digest());
   }

   @Test
   public void digestIsDeterministicAndTheBaseReportIsImmutable() {
      ClarificationReport base = ClarificationReport.from(ClarificationFixtures.openP0());
      String baseDigest = base.digest();
      ResolutionService first = new ResolutionService(base);
      ResolutionService second = new ResolutionService(base);

      ClarificationReport a = first.resolve(
         ResolutionRequest.confirm("Q001", "主管可删除", "产品纪要 C-017", "tester"));
      ClarificationReport b = second.resolve(
         ResolutionRequest.confirm("Q001", "主管可删除", "产品纪要 C-017", "tester"));

      assertEquals(a.digest(), b.digest());
      assertEquals(baseDigest, base.digest());
      assertEquals("", base.question("Q001").productAnswer());
      assertEquals("open", base.question("Q001").resolutionStatus());
      assertNotEquals(baseDigest, a.digest());
   }

   @Test
   public void writesCanonicalReportMarkdownAndResolutionLog() throws Exception {
      Path projectRoot = temp.newFolder("project").toPath();
      Workspace workspace = Workspace.create(projectRoot, "flow-1");
      ResolutionService resolutions = new ResolutionService(workspace,
         ClarificationReport.from(ClarificationFixtures.p0WithAnswer("answered", "")));

      ResolutionReportPair pair = resolvesAndPersists(resolutions);

      Path jsonPath = workspace.resolve("clarification/clarification-report.json");
      Path markdownPath = workspace.resolve("clarification/clarification-report.md");
      Path logPath = workspace.resolve("clarification/resolutions.jsonl");
      assertTrue(Files.isRegularFile(jsonPath));
      assertTrue(Files.isRegularFile(markdownPath));
      assertTrue(Files.isRegularFile(logPath));
      assertFalse(Files.exists(workspace.resolve("approvals/requirements-1.json")));

      Map<String, Object> persisted = (Map<String, Object>) Json.of(
         Files.readString(jsonPath, StandardCharsets.UTF_8)).value();
      assertEquals(Set.of("report_meta", "admission", "requirement_understanding",
         "confirmed_items", "excluded_items", "questions"), persisted.keySet());
      Map<String, Object> persistedQuestion = (Map<String, Object>) ((List<?>) persisted.get("questions")).get(0);
      assertEquals("产品答复：只有主管可以删除", persistedQuestion.get("product_answer"));
      assertEquals("confirmed", ((Map<?, ?>) persistedQuestion.get("resolution")).get("status"));
      assertEquals("产品纪要 C-017", ((Map<?, ?>) persistedQuestion.get("resolution")).get("basis"));
      assertEquals("tester", ((Map<?, ?>) persistedQuestion.get("resolution")).get("actor"));
      Map<String, Object> persistedAdmission = (Map<String, Object>) persisted.get("admission");
      assertEquals("无未解决风险", persistedAdmission.get("largest_risk"));

      String markdown = Files.readString(markdownPath, StandardCharsets.UTF_8);
      assertTrue(markdown.contains("## 1. 开测准入总结"));
      assertTrue(markdown.contains("## 2. 产品核对轻表"));
      assertTrue(markdown.contains("## 3. 可直接复制给产品"));
      assertTrue(markdown.contains("## 4. Excel 交付物"));
      assertTrue(markdown.contains("| 当前最大风险 | 无未解决风险 |"));
      assertFalse(markdown.contains("P0 未确认"));

      String log = Files.readString(logPath, StandardCharsets.UTF_8);
      assertTrue(log.contains("\"question_id\":\"Q001\""));
      assertTrue(log.contains("\"actor\":\"tester\""));
      assertTrue(log.contains("\"basis\":\"产品纪要 C-017\""));
      assertEquals(pair.report().digest(), pair.digestAfterWrite());
   }

   @Test
   public void markdownAlwaysHasTheFourPartContractAndDoesNotFakeAnExcelLink() {
      ClarificationReport report = ClarificationReport.from(
         ClarificationFixtures.p0WithAnswer("answered", ""));

      String markdown = report.markdown();

      assertTrue(markdown.contains("## 1. 开测准入总结"));
      assertTrue(markdown.contains("## 2. 产品核对轻表"));
      assertTrue(markdown.contains("| 优先级 | 需要确认的核心问题 |"));
      assertTrue(markdown.contains("## 3. 可直接复制给产品"));
      assertFalse(markdown.contains("Q001"));
      assertTrue(markdown.contains("## 4. Excel 交付物"));
      assertTrue(markdown.contains("未生成"));
      assertFalse(markdown.contains("http://"));
      assertFalse(markdown.contains("https://"));
   }

   @Test
   public void invalidReportsCannotBecomeAClarificationReport() {
      Map<String, Object> invalid = ClarificationFixtures.baseReport();
      invalid.remove("questions");

      expectIllegalArgument(() -> ClarificationReport.from(invalid), "contract");
   }

   @Test
   public void aFailedBatchDoesNotAdvanceTheInMemoryReport() {
      ResolutionService resolutions = new ResolutionService(
         ClarificationReport.from(ClarificationFixtures.withBulkQuestions(1)));
      String before = resolutions.report().digest();

      expectIllegalArgument(() -> resolutions.resolve(List.of(
         ResolutionRequest.followUp("异常", "删除失败时是否保留原订单状态？", "订单详情", "P1", "tester"),
         ResolutionRequest.confirm("Q999", "答复", "依据", "tester"))), "Q999");

      assertEquals(before, resolutions.report().digest());
      assertEquals(1, resolutions.report().questions().size());
   }

   @Test
   public void unknownQuestionIdsAreRejectedWithoutMutatingTheReport() {
      ResolutionService resolutions = new ResolutionService(
         ClarificationReport.from(ClarificationFixtures.openP0()));

      expectIllegalArgument(() -> resolutions.resolve(
         ResolutionRequest.confirm("Q999", "答复", "依据", "tester")), "Q999");
      assertEquals("open", resolutions.report().question("Q001").resolutionStatus());
   }

   private ResolutionReportPair resolvesAndPersists(ResolutionService resolutions) {
      ClarificationReport report = resolutions.resolve(
         ResolutionRequest.confirm("Q001", "产品答复：只有主管可以删除", "产品纪要 C-017", "tester"));
      return new ResolutionReportPair(report, resolutions.report().digest());
   }

   private static void expectIllegalArgument(Runnable action, String messagePart) {
      try {
         action.run();
         fail("expected IllegalArgumentException");
      } catch (IllegalArgumentException expected) {
         assertTrue(expected.getMessage(), expected.getMessage().toLowerCase(java.util.Locale.ROOT)
            .contains(messagePart.toLowerCase(java.util.Locale.ROOT)));
      }
   }

   private record ResolutionReportPair(ClarificationReport report, String digestAfterWrite) {
   }
}
