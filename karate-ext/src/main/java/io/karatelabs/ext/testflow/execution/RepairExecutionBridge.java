package io.karatelabs.ext.testflow.execution;

import io.karatelabs.ext.testflow.automation.AutomationManifest;
import io.karatelabs.ext.testflow.automation.web.WebBrowserChannel;
import io.karatelabs.ext.testflow.automation.web.WebDriverSession;
import io.karatelabs.ext.testflow.automation.web.WebDriverSessionProvider;
import io.karatelabs.ext.testflow.core.CaseApprovalRequest;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Narrow trusted bridge for post-repair Task 4/5 orchestration.
 *
 * <p>This class exists only so the repair package can reach the execution package's existing
 * channel-owned observation and production formal runner without exposing caller-supplied
 * observation/evidence. It does not create a parallel runner:</p>
 *
 * <ul>
 *   <li>REST authoring validation uses the real local {@link KarateRunGateway} and the
 *       channel-owned {@link RunnerFormalObservationAdapter} (labelled authoring, never formal).</li>
 *   <li>Web authoring validation uses the production Web channel replay with the real robot
 *       {@link WebDriverSessionProvider}; no controlled provider is accepted from callers.</li>
 *   <li>Task 5 execution delegates to the public {@link FormalExecutionService#at(Path)} entry
 *       point, including approval, static eligibility, confirmation settlement, formal evidence
 *       linkage and the complete eligible-suite denominator.</li>
 * </ul>
 */
public final class RepairExecutionBridge {

   private RepairExecutionBridge() {
   }

   /**
    * Runs the exact saved repaired source once as authoring validation evidence. The returned
    * evidence is real, settled and source-bound; it is not a formal confirmation and never writes
    * a business result.
    */
   public static RunEvidence authoringValidation(Workspace workspace, CanonicalCase approvedCase,
                                                 AutomationManifest manifest,
                                                 CaseApprovalRequest.ExecutionPolicy policy,
                                                 String configVersion, Map<String, String> props) {
      Objects.requireNonNull(workspace, "workspace");
      Objects.requireNonNull(approvedCase, "approvedCase");
      Objects.requireNonNull(manifest, "manifest");
      Objects.requireNonNull(policy, "policy");
      if (manifest.scriptRef().endsWith(".js")) {
         return webAuthoringValidation(workspace, approvedCase, manifest, policy);
      }
      return restAuthoringValidation(workspace, approvedCase, manifest, policy, configVersion,
         props == null ? Map.of() : props);
   }

   private static RunEvidence restAuthoringValidation(Workspace workspace,
                                                      CanonicalCase approvedCase,
                                                      AutomationManifest manifest,
                                                      CaseApprovalRequest.ExecutionPolicy policy,
                                                      String configVersion,
                                                      Map<String, String> props) {
      Path projectRoot = workspace.projectRoot();
      String script = workspace.resolve(manifest.scriptRef()).toString();
      RunnerFormalObservationAdapter adapter = new RunnerFormalObservationAdapter(projectRoot,
         manifest.sourceDigest(), manifest.approvedCaseDigest(), policy.targetEnvironment(),
         "rest", policy.allowedHosts(), policy.protocols(), "", RunEvidence.ORIGIN_AUTHORING,
         SuiteRequest.MODE_AUTHORING);
      adapter.bindApproval(workspace);
      KarateRunGateway gateway = new KarateRunGateway(projectRoot, adapter);
      SuiteRequest request = SuiteRequest.builder()
         .paths(script)
         .origin(SuiteRequest.ORIGIN_AUTHORING)
         .mode(SuiteRequest.MODE_AUTHORING)
         .formal(false)
         .caseId(manifest.caseId())
         .approvedCaseDigest(manifest.approvedCaseDigest())
         .sourceDigest(manifest.sourceDigest())
         .env(policy.targetEnvironment())
         .props(props)
         .configVersion(configVersion == null ? "" : configVersion)
         .mockPolicy(policy.mockPolicy())
         .browser(policy.browsers().isEmpty() ? "" : policy.browsers().get(0))
         .protocol(approvedCase.metadataText("protocol"))
         .provider("rest")
         .environment(policy.targetEnvironment())
         .build();
      RunRecord record = gateway.suite(request);
      NativeTransportProof.retainAuthoring(workspace, record);
      return gateway.readEvidence(record.runId());
   }

   private static RunEvidence webAuthoringValidation(Workspace workspace,
                                                     CanonicalCase approvedCase,
                                                     AutomationManifest manifest,
                                                     CaseApprovalRequest.ExecutionPolicy policy) {
      WebDriverSessionProvider provider = WebDriverSessionProvider.robot();
      Path projectRoot = workspace.projectRoot();
      String runId = "repair-authoring-web-" + UUID.randomUUID().toString().substring(0, 8);
      WebDriverSession session = provider.open(projectRoot, runId);
      try {
         RunEvidence formal = WebBrowserChannel.replayForFormal(workspace, runId, approvedCase,
            manifest, policy.targetEnvironment(), session);
         Map<String, Object> attributes = new LinkedHashMap<>(formal.attributes());
         attributes.put("evidenceClass", "repair-authoring-validation");
         return new RunEvidence(formal.schema(), formal.runId(),
            RunEvidence.ORIGIN_AUTHORING, "web-authoring", formal.terminalStatus(),
            formal.settled(), formal.dryRun(), formal.modelInvoked(), formal.cleanReset(),
            formal.simulated(), formal.sourceDigest(), formal.approvedCaseDigest(),
            formal.target(), formal.selectedUnits(), formal.executedUnits(),
            formal.assertions(), formal.artifacts(), attributes);
      } finally {
         provider.close(projectRoot, runId, session);
      }
   }

   /**
    * Delegates one complete regression to the existing Task 5 formal execution service. The
    * returned batch keeps the approved-case denominator and all confirmation/evidence behavior.
    */
   public static FormalRunBatch formalSuite(Workspace workspace,
                                            List<AutomationManifest> manifests,
                                            String configVersion, Map<String, String> props) {
      return formalSuite(workspace, manifests, configVersion, props,
         FormalExecutionService.at(workspace.projectRoot()));
   }

   /** Preserve the owning formal service's immutable trusted-Java driver dependency. */
   public static FormalRunBatch formalSuite(Workspace workspace,
                                            List<AutomationManifest> manifests,
                                            String configVersion, Map<String, String> props,
                                            FormalExecutionService execution) {
      Objects.requireNonNull(workspace, "workspace");
      List<AutomationManifest> copy = new ArrayList<>(
         Objects.requireNonNull(manifests, "manifests"));
      return Objects.requireNonNull(execution, "execution")
         .execute(ExecutionRequest.builder()
            .workspace(workspace)
            .manifests(copy)
            .configVersion(configVersion == null ? "" : configVersion)
            .props(props == null ? Map.of() : props)
            .build());
   }
}
