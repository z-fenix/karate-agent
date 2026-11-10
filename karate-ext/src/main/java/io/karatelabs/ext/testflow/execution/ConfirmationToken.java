package io.karatelabs.ext.testflow.execution;

import java.util.Objects;

/**
 * One durable reservation of a {@link FormalEligibilityKey} in a Workspace-scoped
 * {@link ConfirmationLedger}.
 *
 * <p>The token binds the flow, the exact four-component key, a unique reservation id and the
 * authoring run that justified the product-red eligibility. Only the same token can settle or
 * release its reservation.</p>
 */
public record ConfirmationToken(
   String flowId,
   FormalEligibilityKey key,
   String tokenId,
   String authoringRunId
) {

   public ConfirmationToken {
      flowId = required("flowId", flowId);
      key = Objects.requireNonNull(key, "key");
      tokenId = required("tokenId", tokenId);
      authoringRunId = authoringRunId == null ? "" : authoringRunId;
   }

   private static String required(String name, String value) {
      if (value == null || value.isBlank()) {
         throw new IllegalArgumentException(name + " must not be blank");
      }
      return value;
   }
}
