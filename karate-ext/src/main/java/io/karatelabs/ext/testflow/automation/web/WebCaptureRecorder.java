package io.karatelabs.ext.testflow.automation.web;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.core.ArtifactRef;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import io.karatelabs.ext.testflow.automation.AutomationManifest;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Channel-owned producer of desktop Web capture provenance.
 *
 * <p>This is the only writer of {@code runs/<id>/capture-provenance.json}. A live driver capture
 * adapter records the real DOM, navigation and screenshots, then calls {@link #record} to bind them
 * to the current flow, approved case/definition digest, exact target and CDP/W3C provider. The
 * authoring channel never trusts a caller-authored metadata map. The live browser recorder is not
 * configured in this task; when it is unavailable, authoring fails closed before any evidence is
 * accepted.</p>
 */
public final class WebCaptureRecorder {

   private WebCaptureRecorder() {
   }

   public static void record(Workspace workspace, String captureRunId, CanonicalCase testCase,
                             String provider, String target, String dom, String title,
                             Map<String, String> locators, Map<String, String> texts,
                             boolean navigationReached, List<ArtifactRef> screenshots) {
      Objects.requireNonNull(workspace, "workspace");
      Objects.requireNonNull(testCase, "testCase");
      if (captureRunId == null || !captureRunId.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")
         || captureRunId.contains("..")) {
         throw new IllegalArgumentException("capture run id is not safe");
      }
      Map<String, Object> provenance = new LinkedHashMap<>();
      provenance.put("schema", WebBrowserChannel.CAPTURE_PROVENANCE_SCHEMA);
      provenance.put("producer", WebBrowserChannel.CAPTURE_PRODUCER);
      provenance.put("runId", captureRunId);
      provenance.put("flowId", workspace.flowId());
      provenance.put("caseId", testCase.caseId());
      provenance.put("approvedCaseDigest", AutomationManifest.caseDigest(testCase));
      provenance.put("provider", provider);
      provenance.put("target", target);
      provenance.put("navigation", Map.of("to", target, "reached", navigationReached,
         "title", title == null ? "" : title));
      byte[] domBytes = dom.getBytes(StandardCharsets.UTF_8);
      provenance.put("dom", Map.of("path", "runs/" + captureRunId + "/dom.html",
         "sha256", Sha256.a(domBytes), "size", (long) domBytes.length));
      provenance.put("locators", locators == null ? Map.of() : locators);
      if (texts != null) {
         provenance.put("texts", texts);
      }
      List<Map<String, Object>> screenshotMaps = new ArrayList<>();
      if (screenshots != null) {
         for (ArtifactRef screenshot : screenshots) {
            screenshotMaps.add(Map.of("path", screenshot.path(), "sha256", screenshot.sha256(),
               "size", screenshot.size()));
         }
      }
      provenance.put("screenshots", screenshotMaps);
      workspace.replaceAtomic("runs/" + captureRunId + "/" + WebBrowserChannel
         .CAPTURE_PROVENANCE_FILE,
         (Json.of(provenance).toStringPretty() + "\n").getBytes(StandardCharsets.UTF_8));
   }
}
