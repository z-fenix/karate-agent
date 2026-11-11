package io.karatelabs.ext.testflow.e2e;

import io.karatelabs.ext.testflow.core.CaseApprovalRequest;
import java.util.List;
import java.util.Map;

/** Local read-only scope, no secret values, side effects, recording or external provider. */
final class ExecutionPolicy {
   static final List<String> SELECTED = List.of("API-RED", "API-BOUNDARY", "API-INVALID", "WEB-001");

   static CaseApprovalRequest.ExecutionPolicy localApiAndWeb(String origin) {
      return new CaseApprovalRequest.ExecutionPolicy("owned-local-showcase:" + origin,
         List.of("127.0.0.1"), List.of("http", "rest"), List.of("chrome"),
         List.of("anonymous-local-reader"), List.of(), List.of(), List.of(), "none", 0, 2);
   }

   static Map<String, Object> toMap(CaseApprovalRequest.ExecutionPolicy policy) {
      return Map.ofEntries(Map.entry("targetEnvironment", policy.targetEnvironment()),
         Map.entry("allowedHosts", policy.allowedHosts()), Map.entry("protocols", policy.protocols()),
         Map.entry("browsers", policy.browsers()), Map.entry("accountRoles", policy.accountRoles()),
         Map.entry("secretReferences", policy.secretReferences()), Map.entry("allowedWriteCaseIds", policy.allowedWriteCaseIds()),
         Map.entry("allowedCleanupCaseIds", policy.allowedCleanupCaseIds()), Map.entry("mockPolicy", policy.mockPolicy()),
         Map.entry("maxRetries", policy.maxRetries()), Map.entry("maxRepairs", policy.maxRepairs()));
   }

   private ExecutionPolicy() { }
}
