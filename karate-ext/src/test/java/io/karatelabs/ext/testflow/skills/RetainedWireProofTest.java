package io.karatelabs.ext.testflow.skills;

import io.karatelabs.ext.common.Sha256;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

public class RetainedWireProofTest {
   static String withDetails(String wire, String details) {
      String marker = "\"output_tokens\":19";
      assertEquals(1, wire.split(marker, -1).length - 1);
      return wire.replace(marker, marker + ",\"output_tokens_details\":" + details);
   }

   @Test public void maskedNumericDetailsRoundTripExactlyAndRequireBothDigests() {
      String raw = withDetails(ControlledEvaluationTransportTest.stream("测试", "end_turn"),
         "{\"thinking_tokens\":0, \"safety_tokens\":3}").replace("\n", "\r\n");
      String retained = ControlledEvaluationConfig.loopback(1).redactor().apply(raw);
      assertNotEquals(raw, retained);
      var counters = RetainedWireProof.capture(raw, retained);
      assertEquals(Map.of("thinking_tokens", 0, "safety_tokens", 3), counters);
      var receipt = new HashMap<String, Object>();
      receipt.put("maskedUsageCounters", counters);
      receipt.put("retainedWireResponseDigest", Sha256.a(retained));
      receipt.put("wireResponseDigest", Sha256.a(raw));
      receipt.put("wireBytesDigest", Sha256.a(raw));
      int size = raw.getBytes(StandardCharsets.UTF_8).length;
      receipt.put("wireBytes", size); receipt.put("wireBytesReceived", size);
      assertEquals(raw, RetainedWireProof.verify(receipt, retained));
      for (String key : java.util.List.of("wireBytes", "wireBytesReceived", "wireBytesDigest", "wireResponseDigest", "retainedWireResponseDigest")) {
         var altered = new HashMap<>(receipt); altered.put(key, "incorrect");
         assertThrows(IllegalArgumentException.class, () -> RetainedWireProof.verify(altered, retained));
      }
      receipt.put("maskedUsageCounters", Map.of("thinking_tokens", 0, "safety_tokens", 2));
      assertThrows(IllegalArgumentException.class, () -> RetainedWireProof.verify(receipt, retained));
      assertThrows(IllegalArgumentException.class, () -> RetainedWireProof.capture(raw, retained.replace("测试", "changed")));
   }

   @Test public void onlyBoundedIntegersAtTheAllowedPathsCanBeReconstructed() {
      var redact = ControlledEvaluationConfig.loopback(1).redactor();
      var plain = ControlledEvaluationTransportTest.stream("hello", "end_turn");
      assertTrue(RetainedWireProof.capture(plain, plain).isEmpty());
      for (String details : java.util.List.of("{\"thinking_tokens\":\"sensitive-value\"}", "{\"safety_tokens\":-5}",
            "{\"safety_tokens\":2049}", "{\"other\":{\"thinking_tokens\":1}}")) {
         String raw = withDetails(plain, details);
         String retained = redact.apply(raw);
         assertNotEquals(raw, retained);
         assertThrows(IllegalArgumentException.class, () -> RetainedWireProof.capture(raw, retained));
      }
   }

   @Test public void unicodeSeparatorsWithinSseCommentsDoNotStartEvents() {
      String wire = withDetails(ControlledEvaluationTransportTest.stream("test", "end_turn"),
         "{\"safety_tokens\":3}");
      String data = wire.lines().filter(line -> line.startsWith("data:") && line.contains("output_tokens_details")).findFirst().orElseThrow();
      for (String separator : java.util.List.of("\u0085", "\u2028", "\u2029")) {
         String comment = ": comment" + separator + data + "\r\n";
         String retainedComment = comment.replace("\"safety_tokens\":3", "\"safety_tokens\":\"‹masked›\"");
         assertNotEquals(comment, retainedComment);
         assertThrows(IllegalArgumentException.class, () -> RetainedWireProof.capture(comment + wire, retainedComment + wire));
      }
   }
}
