package io.karatelabs.ext.testflow.automation.kafka;

import io.karatelabs.ext.testflow.automation.ConditionalProtocolChannel;

/** Optional kafka addon. Only SUT-triggered event observation is eligible. */
public final class KafkaAutomationChannel extends ConditionalProtocolChannel {
   public KafkaAutomationChannel() { super("kafka", "io.karatelabs.ext.kafka.KafkaExt"); }
}
