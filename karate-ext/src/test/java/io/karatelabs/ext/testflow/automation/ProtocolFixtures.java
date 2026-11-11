package io.karatelabs.ext.testflow.automation;

import io.karatelabs.ext.testflow.automation.api.ApiFixtures;
import io.karatelabs.ext.testflow.core.CaseApprovalRequest;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Conditional branches use real R/T records written by ApprovalService through ApiFixtures. */
final class ProtocolFixtures {
   static ChannelContext reflectionOnlyWithoutProto() {
      return ChannelContext.of(Map.of("reflection", true), Map.of("target", "grpc://localhost:9000"),
         Set.of("grpc"), List.of());
   }

   static CanonicalCase testCase(String protocol, Map<String, Object> evidence) {
      CanonicalCase base = ApiFixtures.approvedCase();
      Map<String, Object> metadata = new LinkedHashMap<>(base.metadata());
      metadata.put("protocol", protocol);
      metadata.put("requirementCriteria", List.of(ApiFixtures.CRITERION_1));
      metadata.put("target", protocol.equals("websocket") ? "ws://localhost:9000/echo" : protocol + "://localhost:9000");
      metadata.put("evidencePlan", List.of("protocol:" + io.karatelabs.common.Json.of(evidence)));
      return new CanonicalCase(base.caseId(), base.module(), base.title(), base.preconditions(),
         base.steps(), base.expectedResult(), base.priority(), base.executionResult(),
         base.caseSet(), base.gap(), metadata);
   }

   static Map<String, Object> webEvidence() {
      return Map.of("frame", "hello", "expectedFrame", "hello", "lifecycle", "start-send-pop-stop");
   }

   static AuthoringContext approved(Path root, String protocol, Map<String, Object> evidence,
                                     ChannelContext hints) {
      CanonicalCase testCase = testCase(protocol, evidence);
      var policy = new CaseApprovalRequest.ExecutionPolicy("local", List.of("localhost"),
         List.of(protocol), List.of(), List.of("qa"), List.of(), List.of(), List.of(), "none", 0, 0);
      var fixture = ApiFixtures.installAuthoringWorkspace(root, testCase, policy);
      return new AuthoringContext(fixture.workspace(), fixture.approval(), fixture.context().selectedCaseIds(),
         policy, testCase, AutomationManifest.caseDigest(testCase), hints);
   }
}
