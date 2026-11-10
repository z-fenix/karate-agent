package io.karatelabs.ext.testflow.design;

import io.karatelabs.ext.testflow.core.ApprovalRequiredException;
import io.karatelabs.ext.testflow.core.Workspace;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Deterministic, read-only audit contract.
 *
 * <p>Audit never repairs IDs/cases and never mutates the canonical document. Structural findings
 * are deterministic Java checks; live-model semantic judgement is a separate, unavailable
 * evaluation and is never claimed as a deterministic PASS.</p>
 */
public class CaseAuditServiceTest {

   private static final String CANONICAL = "design/canonical-cases.json";
   private static final String AUDIT = "design/case-audit.json";
   private static final String AUDIT_MD = "design/case-audit.md";

   @Rule
   public TemporaryFolder temp = new TemporaryFolder();

   @Test
   public void auditCannotMutateCasesAndRevisionRequiresExternalAuthorization() {
      CaseAuditService service = new CaseAuditService();
      String before = DesignFixtures.digest();

      CaseAudit audit = service.audit(DesignFixtures.auditWithDuplicateIntent());

      assertEquals(before, DesignFixtures.digest());
      assertEquals(CaseAudit.ADMISSIBLE, audit.admission());
      assertTrue("duplicate intent must be reported",
         audit.findings().stream().anyMatch(f -> "audit.duplicate.intent".equals(f.code())));
      assertThrows(ApprovalRequiredException.class,
         () -> new CaseRevisionService().revise(
            RevisionRequest.withoutHumanActor(DesignFixtures.renameRequest())));
   }

   @Test
   public void deterministicStructuralFindingsAreSeparateFromSemanticEvaluation() {
      CaseAudit audit = new CaseAuditService().audit(DesignFixtures.auditWithDuplicateIntent());

      assertEquals(CaseAudit.SEVERITY_NON_BLOCKING,
         audit.findings().stream()
            .filter(f -> "audit.duplicate.intent".equals(f.code()))
            .findFirst().orElseThrow().severity());
      assertEquals(CaseAudit.SemanticEvaluation.NOT_RUN, audit.semanticEvaluation().status());
      assertTrue(audit.semanticEvaluation().reason().contains("EVALUATION_UNAVAILABLE"));
      assertTrue("L0 rejection is not proof of semantic coverage",
         audit.findings().stream().anyMatch(
            f -> "audit.semantic.clear-area-unverified".equals(f.code())));
   }

   @Test
   public void l1FormalCaseCannotUseAnUnresolvedConflictAsAClearArea() {
      CaseAudit audit = new CaseAuditService().audit(DesignFixtures.auditWithClearAreaConflict());

      assertEquals(CaseAudit.REVISION_ADMISSIBLE, audit.admission());
      assertTrue(audit.blockingFindings().stream()
         .anyMatch(f -> "audit.clear-area.violation".equals(f.code())));
      assertTrue(audit.evidenceLimitations().stream()
         .anyMatch(limit -> limit.contains("L1")));
      assertEquals(CaseAudit.SemanticEvaluation.NOT_RUN, audit.semanticEvaluation().status());
   }

   @Test
   public void l0EvidenceIsInsufficientRatherThanProvingAnything() {
      CaseAudit audit = new CaseAuditService().audit(DesignFixtures.auditWithL0Evidence());

      assertEquals(CaseAudit.INSUFFICIENT, audit.admission());
      assertTrue(audit.evidenceLimitations().stream()
         .anyMatch(limit -> limit.contains("L0")));
      assertTrue(audit.blockingFindings().stream()
         .anyMatch(f -> "audit.evidence.insufficient".equals(f.code())));
   }

   @Test
   public void auditPersistsMachineReadableArtifactsWithoutChangingTheCanonicalDocument()
      throws Exception {
      Path root = temp.newFolder("audit-files").toPath();
      DesignFixtures.installCaseReviewForReview(root);
      Workspace workspace = DesignFixtures.workspace();
      byte[] before = Files.readAllBytes(workspace.resolve(CANONICAL));
      String beforeDigest = DesignFixtures.canonicalDefinitionDigest(workspace);

      CaseAudit audit = new CaseAuditService().audit(AuditRequest.of(workspace, true));

      assertEquals(CaseAudit.ADMISSIBLE, audit.admission());
      assertTrue(Files.isRegularFile(workspace.resolve(AUDIT)));
      assertTrue(Files.isRegularFile(workspace.resolve(AUDIT_MD)));
      assertTrue(new String(Files.readAllBytes(workspace.resolve(AUDIT)),
         StandardCharsets.UTF_8).contains("\"admission\""));
      assertEquals(beforeDigest, DesignFixtures.canonicalDefinitionDigest(workspace));
      assertTrue(java.util.Arrays.equals(before, Files.readAllBytes(workspace.resolve(CANONICAL))));
   }

   @Test
   public void duplicateIntentDetectionUsesSubstanceNotSimilarTitles() {
      CaseAudit audit = new CaseAuditService().audit(DesignFixtures.auditWithSimilarTitles());

      assertFalse("similar titles with different substance are not duplicates",
         audit.findings().stream().anyMatch(f -> "audit.duplicate.intent".equals(f.code())));
      assertNotEquals(0, audit.findings().size());
   }
}
