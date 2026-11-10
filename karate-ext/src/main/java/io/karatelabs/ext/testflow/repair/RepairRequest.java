package io.karatelabs.ext.testflow.repair;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Explicit, separate repair request for one already-diagnosed automation defect.
 *
 * <p>The request carries exact before/after source bytes, the approved protected context, the
 * diagnosis run it follows and the evidence references to persist. It is not a permit: the
 * service re-checks the diagnosis, the protected diff and the durable shared budget.</p>
 */
public record RepairRequest(
   String attemptId,
   RepairContext context,
   String diagnosisRunId,
   byte[] before,
   byte[] after,
   List<String> evidenceRefs
) {

   private static final Pattern ATTEMPT_ID =
      Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}");

   public RepairRequest {
      if (attemptId == null || !ATTEMPT_ID.matcher(attemptId).matches()) {
         throw new IllegalArgumentException(
            "attemptId must be a stable id: letters/digits then letters, digits, '.', ':', '_' or '-'");
      }
      context = Objects.requireNonNull(context, "context");
      diagnosisRunId = diagnosisRunId == null ? "" : diagnosisRunId;
      before = before == null ? null : before.clone();
      after = after == null ? null : after.clone();
      List<String> copy = new ArrayList<>(Objects.requireNonNull(evidenceRefs, "evidenceRefs"));
      for (String reference : copy) {
         if (reference == null || reference.isBlank()) {
            throw new IllegalArgumentException("evidenceRefs must not contain blank values");
         }
      }
      evidenceRefs = List.copyOf(copy);
   }

   @Override
   public byte[] before() {
      return before == null ? null : before.clone();
   }

   @Override
   public byte[] after() {
      return after == null ? null : after.clone();
   }
}
