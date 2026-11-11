package io.karatelabs.ext.testflow.automation.websocket;

import io.karatelabs.ext.testflow.automation.ConditionalProtocolChannel;

/** Built-in feature DSL only; no live exploration namespace and weaker observed coverage. */
public final class WebSocketAutomationChannel extends ConditionalProtocolChannel {
   public WebSocketAutomationChannel() { super("websocket", "io.karatelabs.ext.websocket.WebsocketExt"); }
}
