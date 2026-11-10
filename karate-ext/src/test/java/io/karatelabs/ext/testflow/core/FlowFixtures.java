package io.karatelabs.ext.testflow.core;

import java.util.LinkedHashMap;
import java.util.Map;

final class FlowFixtures {

   static final String FLOW_ID = "flow-1";
   static final String ANALYSIS_ID = "analysis-1";

   private FlowFixtures() {
   }

   static TestFlowSnapshot newMainFlow() {
      return new TestFlowSnapshot(
         FLOW_ID,
         TestFlowSnapshot.SCHEMA,
         TestFlowMode.REQUIREMENT_TO_AUTOMATION,
         TestFlowState.NEW,
         1,
         Map.of()
      );
   }

   static TestFlowSnapshot newAnalysisFlow() {
      return new TestFlowSnapshot(
         ANALYSIS_ID,
         TestFlowSnapshot.SCHEMA,
         TestFlowMode.ANALYSIS,
         TestFlowState.NEW,
         1,
         Map.of()
      );
   }

   static TestFlowSnapshot mainAt(TestFlowState state) {
      return newMainFlow().withState(state);
   }

   static TestFlowSnapshot analysisAt(TestFlowState state) {
      return newAnalysisFlow().withState(state);
   }

   static Map<String, Object> data(Object... keyValues) {
      if (keyValues.length % 2 != 0) {
         throw new IllegalArgumentException("key/value pairs required");
      }
      Map<String, Object> map = new LinkedHashMap<>();
      for (int i = 0; i < keyValues.length; i += 2) {
         map.put(String.valueOf(keyValues[i]), keyValues[i + 1]);
      }
      return map;
   }
}
