package io.karatelabs.ext.testflow.analysis;

import io.karatelabs.common.Json;
import io.karatelabs.ext.max.TestFlowCommand;
import io.karatelabs.ext.testflow.TestFlowService;
import io.karatelabs.ext.testflow.analysis.linkage.LinkageFixtures;
import io.karatelabs.ext.testflow.analysis.regression.RegressionFixtures;
import io.karatelabs.ext.testflow.analysis.regression.RegressionScopeImporter;
import io.karatelabs.ext.testflow.core.TestFlowState;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import picocli.CommandLine;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * End-to-end CLI acceptance for the auxiliary analysis control plane.
 *
 * <p>Uses the production {@link TestFlowCommand} and {@link TestFlowService} paths only: analyze,
 * digest-bound review, link-regression and import-regression. The fixtures provide explicit R
 * approvals/initial Design through production services; no test mutates {@code flow.json} to
 * create the association. No automation, database, tracker or network action is permitted.</p>
 */
public class AuxiliaryWorkflowIT {

   @Rule
   public TemporaryFolder temp = new TemporaryFolder();

   private Path root;

   @Before
   public void setUp() throws Exception {
      root = temp.newFolder("aux-acceptance-" + System.nanoTime()).toPath();
   }

   @Test
   public void cliAnalyzeReviewAndRegressionImportAreProductionReachableWithoutSideEffects()
      throws Exception {
      RegressionFixtures.install(root);
      RegressionFixtures.MainFlow main = RegressionFixtures.installMainFlowWithInitialDesign(root);
      List<String> before = files(root);

      Path inputFile = root.resolve("inputs/standalone-regression.json");
      writeJson(inputFile, RegressionFixtures
         .repeatCallbackWithHistoricalP0("cli-regression-analysis").toInputs());

      Cli analyzed = invoke("analyze", "cli-regression-flow", "--root", root.toString(),
         "--workflow-kind", "regression", "--trigger-origin", "user_supplied",
         "--input-file", inputFile.toString());
      assertEquals(analyzed.err, 0, analyzed.code);
      Map<String, Object> analysis = json(analyzed.out);
      assertEquals("regression", analysis.get("workflow"));
      assertEquals("unreviewed", analysis.get("reviewStatus"));
      String analysisId = String.valueOf(analysis.get("analysisId"));
      String reportDigest = String.valueOf(analysis.get("reportDigest"));
      assertEquals("standalone regression must expose its regression identity",
         analysisId, analysis.get("regressionAnalysisId"));
      assertEquals(reportDigest, analysis.get("regressionDigest"));

      Path report = AnalysisReviewService.reportPath(root, analysisId);
      assertEquals(reportDigest,
         io.karatelabs.ext.common.Sha256.a(Files.readAllBytes(report)));
      Map<String, Object> document = json(report);
      assertNull(document.get("businessTestVerdict"));
      assertNull(((Map<?, ?>) document.get("regression")).get("releaseDecision"));

      Cli reviewed = invoke("review", "--root", root.toString(),
         "--analysis-id", analysisId, "--reviewer", "tester",
         "--expected-report-digest", reportDigest, "--comments", "reviewed exact content");
      assertEquals(reviewed.err, 0, reviewed.code);
      Map<String, Object> review = json(reviewed.out);
      assertEquals("reviewed", review.get("reviewStatus"));
      assertEquals(analysisId, review.get("analysisId"));
      assertFalse(((Map<?, ?>) review.get("permissions")).values().stream()
         .anyMatch(Boolean.TRUE::equals));

      Cli linked = invoke("link-regression", main.flowId(), "--root", root.toString(),
         "--analysis-id", analysisId, "--expected-report-digest", reportDigest,
         "--actor", "tester", "--origin", "cli");
      assertEquals(linked.err, 0, linked.code);
      assertFalse(Boolean.TRUE.equals(json(linked.out).get("executed")));

      Cli imported = invoke("import-regression", main.flowId(), "--root", root.toString(),
         "--analysis-id", analysisId, "--expected-report-digest", reportDigest);
      assertEquals(imported.err, 0, imported.code);
      Map<String, Object> importResult = json(imported.out);
      assertEquals("AUDITING", importResult.get("state"));
      assertFalse(Boolean.TRUE.equals(importResult.get("executed")));
      assertTrue(Boolean.TRUE.equals(importResult.get("requiresAudit")));
      assertTrue(Boolean.TRUE.equals(importResult.get("requiresCaseApproval")));
      assertEquals(TestFlowState.AUDITING,
         TestFlowService.at(root).status(main.flowId()).state());
      assertTrue(Files.isRegularFile(
         main.workspace().resolve(RegressionScopeImporter.SCOPE_JSON)));

      // Content-bound review: changing the Markdown invalidates the earlier binding.
      Path markdown = report.getParent().resolve("report.md");
      byte[] original = Files.readAllBytes(markdown);
      Files.write(markdown, (new String(original, StandardCharsets.UTF_8) + "\nchanged\n")
         .getBytes(StandardCharsets.UTF_8));
      Cli stale = invoke("review", "--root", root.toString(),
         "--analysis-id", analysisId, "--reviewer", "tester",
         "--expected-report-digest", reportDigest, "--comments", "stale");
      assertEquals("stale review must be a client conflict", 5, stale.code);
      Files.write(markdown, original);

      assertNoAutomationDatabaseTrackerOrNetworkSideEffects(before);
   }

   @Test
   public void cliLinkageAnalyzeKeepsChildReportsAndImportsThroughAuditT() throws Exception {
      LinkageFixtures.install(root);
      RegressionFixtures.MainFlow main = LinkageFixtures.installRegressionMainFlow();
      List<String> before = files(root);

      Path inputFile = root.resolve("inputs/linkage.json");
      writeJson(inputFile, LinkageFixtures.withOptionalPromptBranch().toInputs());

      Cli analyzed = invoke("analyze", "cli-linkage-flow", "--root", root.toString(),
         "--workflow-kind", "linkage", "--trigger-origin", "formal_run",
         "--formal-failure-ref", LinkageFixtures.formalFailureRef(),
         "--input-file", inputFile.toString());
      assertEquals(analyzed.err, 0, analyzed.code);
      Map<String, Object> analysis = json(analyzed.out);
      assertEquals("linkage", analysis.get("workflow"));
      assertEquals("complete", analysis.get("linkageStatus"));
      assertEquals(List.of("bug", "log", "sql", "regression"),
         analysis.get("childWorkflowOrder"));

      String analysisId = String.valueOf(analysis.get("analysisId"));
      String reportDigest = String.valueOf(analysis.get("reportDigest"));
      Map<String, Object> index = json(AnalysisReviewService.reportPath(root, analysisId));
      Map<String, Object> linkage = object(index.get("linkage"));
      assertEquals("complete", linkage.get("linkageStatus"));
      List<?> childReports = (List<?>) linkage.get("childReports");
      assertEquals(4, childReports.size());
      for (Object raw : childReports) {
         Map<String, Object> child = object(raw);
         assertEquals(Boolean.TRUE, child.get("derivedReference"));
         Path childReport = AnalysisReviewService.reportPath(root,
            String.valueOf(child.get("analysisId")));
         assertEquals(child.get("reportDigest"),
            io.karatelabs.ext.common.Sha256.a(Files.readAllBytes(childReport)));
      }
      Map<String, Object> prompt = object(linkage.get("optionalPrompt"));
      assertEquals(Boolean.FALSE, prompt.get("mandatory"));
      assertEquals("bug-analysis-prompt", prompt.get("purpose"));

      Cli reviewed = invoke("review", "--root", root.toString(),
         "--analysis-id", analysisId, "--reviewer", "tester",
         "--expected-report-digest", reportDigest, "--comments", "reviewed linkage index");
      assertEquals(reviewed.err, 0, reviewed.code);
      assertEquals("reviewed", json(reviewed.out).get("reviewStatus"));

      Cli linked = invoke("link-regression", main.flowId(), "--root", root.toString(),
         "--analysis-id", analysisId, "--expected-report-digest", reportDigest,
         "--actor", "tester", "--origin", "cli");
      assertEquals(linked.err, 0, linked.code);

      String regressionDigest = String.valueOf(linkage.get("regressionDigest"));
      Cli imported = invoke("import-regression", main.flowId(), "--root", root.toString(),
         "--analysis-id", analysisId, "--expected-report-digest", regressionDigest);
      assertEquals(imported.err, 0, imported.code);
      Map<String, Object> importResult = json(imported.out);
      assertEquals("AUDITING", importResult.get("state"));
      assertFalse(Boolean.TRUE.equals(importResult.get("executed")));
      assertEquals(TestFlowState.AUDITING,
         TestFlowService.at(root).status(main.flowId()).state());

      Map<String, Object> scope = RegressionFixtures.readJson(
         main.workspace().resolve(RegressionScopeImporter.SCOPE_JSON));
      assertEquals(linkage.get("regressionAnalysisId"), scope.get("analysisId"));
      assertNull(scope.get("releaseDecision"));
      assertNull(scope.get("businessTestVerdict"));

      assertNoAutomationDatabaseTrackerOrNetworkSideEffects(before);
   }

   private Cli invoke(String... args) {
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      ByteArrayOutputStream err = new ByteArrayOutputStream();
      PrintStream previousOut = System.out;
      PrintStream previousErr = System.err;
      System.setOut(new PrintStream(out, true, StandardCharsets.UTF_8));
      System.setErr(new PrintStream(err, true, StandardCharsets.UTF_8));
      try {
         TestFlowCommand command = new TestFlowCommand();
         int code = new CommandLine(command).execute(args);
         return new Cli(code, out.toString(StandardCharsets.UTF_8),
            err.toString(StandardCharsets.UTF_8));
      } finally {
         System.setOut(previousOut);
         System.setErr(previousErr);
      }
   }

   private record Cli(int code, String out, String err) {
   }

   private static Map<String, Object> json(String text) {
      String json = text == null ? "" : text.trim();
      String[] lines = json.split("\\R");
      int start = -1;
      int end = -1;
      for (int i = 0; i < lines.length; i++) {
         if (start < 0 && "{".equals(lines[i])) {
            start = i;
         }
         if ("}".equals(lines[i])) {
            end = i;
         }
      }
      if (start >= 0 && end >= start) {
         StringBuilder extracted = new StringBuilder();
         for (int i = start; i <= end; i++) {
            extracted.append(lines[i]).append('\n');
         }
         json = extracted.toString().trim();
      }
      Object parsed = Json.parseStrict(json);
      if (!(parsed instanceof Map<?, ?> map)) {
         throw new IllegalStateException("expected CLI JSON output, got: " + text);
      }
      Map<String, Object> values = new LinkedHashMap<>();
      map.forEach((key, value) -> values.put(String.valueOf(key), value));
      return values;
   }

   private static Map<String, Object> json(Path path) {
      try {
         return json(Files.readString(path, StandardCharsets.UTF_8));
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
   }

   @SuppressWarnings("unchecked")
   private static Map<String, Object> object(Object value) {
      if (!(value instanceof Map<?, ?> map)) {
         throw new IllegalStateException("expected a JSON object");
      }
      Map<String, Object> copy = new LinkedHashMap<>();
      map.forEach((key, item) -> copy.put(String.valueOf(key), item));
      return copy;
   }

   private static void writeJson(Path path, Map<String, Object> value) {
      try {
         Files.createDirectories(path.getParent());
         Files.write(path, (Json.of(value).toStringPretty() + "\n")
            .getBytes(StandardCharsets.UTF_8));
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
   }

   private void assertNoAutomationDatabaseTrackerOrNetworkSideEffects(List<String> before)
      throws Exception {
      List<String> added = new ArrayList<>(files(root));
      added.removeAll(before);
      List<String> forbidden = new ArrayList<>();
      for (String relative : added) {
         if (relative.contains("/automation/") || relative.contains("/runs/")
            || relative.contains("/bugs/") || relative.contains("/tracker")
            || relative.contains("/database/") || relative.contains("/db/")
            || relative.contains("/network/") || relative.endsWith(".feature")) {
            forbidden.add(relative);
         }
      }
      assertTrue("auxiliary workflows must not start automation/database/tracker/network "
         + "actions: " + forbidden, forbidden.isEmpty());
      assertFalse("hostile SQL text must never be executed",
         Files.exists(root.resolve("PWNED-BY-SQL")));
   }

   private static List<String> files(Path root) {
      try (Stream<Path> stream = Files.walk(root)) {
         return stream.filter(Files::isRegularFile)
            .map(path -> root.relativize(path).toString().replace('\\', '/'))
            .sorted().toList();
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
   }
}
