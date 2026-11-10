package io.karatelabs.ext.testflow.core;

/**
 * The two supported workflow modes. The wire form is persisted in {@code flow.json}.
 */
public enum TestFlowMode {

   REQUIREMENT_TO_AUTOMATION("requirement-to-automation"),
   ANALYSIS("analysis");

   private final String wireName;

   TestFlowMode(String wireName) {
      this.wireName = wireName;
   }

   public String wireName() {
      return wireName;
   }

   public static TestFlowMode fromWire(String value) {
      if (value != null) {
         for (TestFlowMode mode : values()) {
            if (mode.wireName.equals(value)) {
               return mode;
            }
         }
      }
      throw new IllegalArgumentException("unknown test flow mode: " + value);
   }
}
