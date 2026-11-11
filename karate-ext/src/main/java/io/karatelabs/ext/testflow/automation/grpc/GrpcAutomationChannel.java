package io.karatelabs.ext.testflow.automation.grpc;

import io.karatelabs.ext.testflow.automation.ConditionalProtocolChannel;

/** Optional grpc addon. No base dependency, live reflection probe, or fictitious mock. */
public final class GrpcAutomationChannel extends ConditionalProtocolChannel {
   public GrpcAutomationChannel() { super("grpc", "io.karatelabs.ext.grpc.GrpcExt"); }
}
