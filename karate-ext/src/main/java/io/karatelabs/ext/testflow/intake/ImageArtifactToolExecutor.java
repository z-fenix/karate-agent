package io.karatelabs.ext.testflow.intake;

import io.karatelabs.ext.agent.runtime.AgentArtifact;
import io.karatelabs.ext.agent.runtime.ToolExecutor;
import io.karatelabs.ext.agent.runtime.ToolResult;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Synchronous tool wrapper that turns queued {@code Doc.inspectImage(id)} requests into real
 * image {@link AgentArtifact}s on the delegate's tool result.
 *
 * <p>The delegate runs first, so the normal "only the first fenced block executes" rule is
 * unchanged. Only after the artifacts have been attached are evidence ID/digest/run/iteration
 * delivery records written; a failed tool call discards queued requests without recording
 * anything.</p>
 */
public final class ImageArtifactToolExecutor implements ToolExecutor {

   private final ToolExecutor delegate;
   private final PrototypeImageToolkit toolkit;
   private final ImageInspectionLedger ledger;
   private volatile String runId = "unassigned";
   private int iteration;

   public ImageArtifactToolExecutor(ToolExecutor delegate, PrototypeImageToolkit toolkit,
                                    ImageInspectionLedger ledger) {
      this.delegate = Objects.requireNonNull(delegate, "delegate");
      this.toolkit = Objects.requireNonNull(toolkit, "toolkit");
      this.ledger = Objects.requireNonNull(ledger, "ledger");
   }

   /**
    * Sets the durable stage run identifier recorded with each delivered image.
    */
   public ImageArtifactToolExecutor withRunId(String runId) {
      if (runId == null || runId.isBlank()) {
         throw new IllegalArgumentException("runId must not be blank");
      }
      this.runId = runId;
      return this;
   }

   @Override
   public ToolResult a(String code) throws ToolExecutionException {
      toolkit.discardQueued();
      ToolResult result;
      try {
         result = delegate.a(code);
      } catch (ToolExecutionException e) {
         toolkit.discardQueued();
         throw e;
      } catch (RuntimeException e) {
         toolkit.discardQueued();
         throw e;
      }
      List<PrototypeImageToolkit.Delivery> deliveries;
      try {
         deliveries = toolkit.drainDeliveries();
      } catch (RuntimeException e) {
         throw new ToolExecutionException("image evidence delivery failed: " + e.getMessage(), e, "");
      }
      int deliveredAt = ++iteration;
      List<AgentArtifact> artifacts = new ArrayList<>(result.artifacts());
      for (PrototypeImageToolkit.Delivery delivery : deliveries) {
         artifacts.add(delivery.artifact());
      }
      ToolResult combined = new ToolResult(result.value(), artifacts);
      for (PrototypeImageToolkit.Delivery delivery : deliveries) {
         ledger.recordDelivered(delivery.evidenceId(), delivery.sha256(), delivery.mediaType(),
            delivery.size(), runId, deliveredAt);
      }
      return combined;
   }

   @Override
   public void a(String name, Object value) {
      delegate.a(name, value);
   }

   @Override
   public Map<String, Object> a() {
      return delegate.a();
   }
}
