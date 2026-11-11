package io.karatelabs.ext.testflow.analysis.regression;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The shared and deterministic regression risk policy (§9.10.1).
 *
 * <p>Every row carries a P0–P3 risk with a business-impact reason and the fixed priority mapping
 * {@code P0→必须}, {@code P1→重点}, {@code P2/P3→可选}. Defaults are floors, not verdicts:
 * payment/refund/order-status changes are at least P1; idempotency, repeated callback and repeated
 * charge scenarios are P0; a match against a historical P0 category raises the floor to P1. A
 * specific reason or explicit higher risk may raise a row, never lower it, and the policy never
 * flattens every row to the same level. Risk is independent of case priority and Bug
 * severity/priority.</p>
 */
public final class RegressionRiskPolicy {

   public static final String P0 = "P0";
   public static final String P1 = "P1";
   public static final String P2 = "P2";
   public static final String P3 = "P3";

   public static final String MUST = "必须";
   public static final String FOCUS = "重点";
   public static final String OPTIONAL = "可选";

   private static final List<String> PAYMENT_TERMS = List.of(
      "支付", "付款", "收款", "退款", "订单", "交易", "金额");
   private static final List<String> IDEMPOTENT_TERMS = List.of(
      "幂等", "重复回调", "重复扣款", "重复提交", "重复支付", "重复请求", "重试");

   private RegressionRiskPolicy() {
   }

   public static String priority(String risk) {
      if (P0.equals(risk)) {
         return MUST;
      }
      if (P1.equals(risk)) {
         return FOCUS;
      }
      if (P2.equals(risk) || P3.equals(risk)) {
         return OPTIONAL;
      }
      throw new IllegalArgumentException("unknown regression risk: " + risk);
   }

   public static boolean paymentDomain(String module, String scenario, String triggerReason) {
      String joined = join(module, scenario, triggerReason);
      for (String term : PAYMENT_TERMS) {
         if (joined.contains(term)) {
            return true;
         }
      }
      return false;
   }

   public static boolean idempotent(String module, String scenario, String triggerReason) {
      String joined = join(module, scenario, triggerReason);
      for (String term : IDEMPOTENT_TERMS) {
         if (joined.contains(term)) {
            return true;
         }
      }
      return false;
   }

   public static RiskEvaluation evaluate(String module, String scenario, String triggerReason,
                                         String relation, String historicalRisk,
                                         String explicitRisk) {
      List<String> reasons = new ArrayList<>();
      int floor = RegressionScenario.DIRECT.equals(relation) ? rank(P2) : rank(P3);
      if (RegressionScenario.DIRECT.equals(relation)) {
         reasons.add("直接改动模块，默认 P2");
      } else {
         reasons.add("影响/推断关系，默认 P3");
      }
      if (paymentDomain(module, scenario, triggerReason)) {
         floor = Math.max(floor, rank(P1));
         reasons.add("支付/退款/订单状态变化默认至少 P1");
      }
      if (idempotent(module, scenario, triggerReason)) {
         floor = Math.max(floor, rank(P0));
         reasons.add("幂等/重复回调/重复扣款场景默认 P0");
      }
      if (P0.equals(historicalRisk)) {
         floor = Math.max(floor, rank(P1));
         reasons.add("匹配历史 P0 类别，风险下限 P1");
      }
      if (explicitRisk != null) {
         int explicit = rank(explicitRisk);
         if (explicit > floor) {
            floor = explicit;
            reasons.add("项目证据提升至 " + explicitRisk);
         }
      }
      String risk = risk(floor);
      return new RiskEvaluation(risk, priority(risk), String.join("；", reasons));
   }

   private static String join(String... values) {
      StringBuilder out = new StringBuilder();
      for (String value : values) {
         if (value != null) {
            out.append(value.toLowerCase(Locale.ROOT));
         }
      }
      return out.toString();
   }

   private static int rank(String risk) {
      return switch (risk) {
         case P0 -> 3;
         case P1 -> 2;
         case P2 -> 1;
         case P3 -> 0;
         default -> throw new IllegalArgumentException("unknown regression risk: " + risk);
      };
   }

   private static String risk(int rank) {
      return switch (rank) {
         case 3 -> P0;
         case 2 -> P1;
         case 1 -> P2;
         default -> P3;
      };
   }

   /** One deterministic risk decision for a regression row. */
   public record RiskEvaluation(String risk, String priority, String reason) {
   }
}
