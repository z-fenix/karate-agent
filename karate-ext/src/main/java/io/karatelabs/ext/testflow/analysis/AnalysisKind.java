package io.karatelabs.ext.testflow.analysis;

/**
 * The auxiliary toolbox workflows enumerated by the design (§9.10).
 *
 * <p>One analysis task selects exactly one kind. Linkage is the only kind allowed to compose the
 * other child workflows, and it does so in the fixed Bug → Log → SQL → Regression order.
 * {@code kind} is the only top-level workflow discriminator; later tasks add typed projections
 * without changing this set or the common envelope semantics.</p>
 */
public enum AnalysisKind {

   REGRESSION("regression"),
   LOG("log"),
   BUG("bug"),
   SQL("sql"),
   PROMPT("prompt"),
   LINKAGE("linkage");

   private final String wireName;

   AnalysisKind(String wireName) {
      this.wireName = wireName;
   }

   public String wireName() {
      return wireName;
   }

   public static AnalysisKind fromWire(String value) {
      if (value != null) {
         for (AnalysisKind kind : values()) {
            if (kind.wireName.equals(value)) {
               return kind;
            }
         }
      }
      throw new IllegalArgumentException("unknown analysis workflow kind: " + value);
   }
}
