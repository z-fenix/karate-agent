package io.karatelabs.ext.testflow.skills;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.karatelabs.common.Json;
import io.karatelabs.ext.agent.llm.LlmMessage;
import io.karatelabs.ext.agent.llm.LlmResponse;
import io.karatelabs.ext.common.Sha256;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.reflect.Field;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import org.apache.hc.client5.http.impl.async.CloseableHttpAsyncClient;
import org.apache.hc.core5.concurrent.FutureCallback;
import org.apache.hc.core5.function.Supplier;
import org.apache.hc.core5.http.HttpException;
import org.apache.hc.core5.http.HttpHost;
import org.apache.hc.core5.http.nio.AsyncPushConsumer;
import org.apache.hc.core5.http.nio.AsyncRequestProducer;
import org.apache.hc.core5.http.nio.AsyncResponseConsumer;
import org.apache.hc.core5.http.nio.HandlerFactory;
import org.apache.hc.core5.http.protocol.HttpContext;
import org.apache.hc.core5.io.CloseMode;
import org.apache.hc.core5.reactor.IOReactorStatus;
import org.apache.hc.core5.util.TimeValue;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/**
 * Owned mechanism regressions, not model-quality or full-v11 authentication-cost evidence.
 * The monitor models time spent in real reserve; the adapter models delay after a caller check.
 * Neither changes the cumulative deadline, arguments, original Apache client or returned Future.
 * INFRASTRUCTURE/SETUP failures are not the intended behavioral RED (or future GREEN).
 */
public class ControlledEvaluationDispatchDeadlineTest {
   @Rule public TemporaryFolder temp = new TemporaryFolder();
   private static final String TEXT = "fixture decision";
   private static final String WIRE = ControlledEvaluationTransportTest.stream(TEXT, "end_turn");
   private static final byte[] WIRE_BYTES = WIRE.getBytes(StandardCharsets.UTF_8);
   private static final long TIMEOUT_MILLIS = 5000;
   private static final long JOIN_SECONDS = 10;

   @Test public void adapterDelegatesRealOwnedSseWithoutChangingFuture() throws Exception {
      try (var f = new Fixture(temp.newFolder().toPath())) {
         f.open(true);
         f.adapter.release.countDown();
         f.startCaller();
         f.awaitCaller(false);
         f.assertAdapterHealthy();
         assertEquals(1, f.adapter.entries.get());
         assertEquals(1, f.adapter.delegations.get());
         assertEquals(Outcome.SUCCESS, f.adapter.outcome.get());
         f.assertSameFuture();
         var receipt = f.settledReceipt();
         f.assertValidOwnedSuccess(receipt);
         setup(f.callerFailure.get() == null, "positive caller failed", f.callerFailure.get());
         assertNotNull(f.response.get());
         assertEquals(TEXT, f.response.get().text());
         assertEquals("OBSERVED", receipt.get("status"));
         assertEquals(1, receipt.get("dispatches"));
         assertEquals(true, receipt.get("requestObserved"));
      }
   }

   @Test public void expiryWhileWaitingForRealReserveNeverEnqueues() throws Exception {
      reserveBoundary(false);
   }

   @Test public void cancellationWhileWaitingForRealReserveNeverEnqueues() throws Exception {
      reserveBoundary(true);
   }

   @Test public void expiryAfterExecuteEntryCannotPassFinalOutboundObserver() throws Exception {
      outboundBoundary(false);
   }

   @Test public void cancellationAfterExecuteEntryCannotPassFinalOutboundObserver() throws Exception {
      outboundBoundary(true);
   }

   private void reserveBoundary(boolean cancel) throws Exception {
      try (var f = new Fixture(temp.newFolder().toPath())) {
         f.open(false);
         // disabledThinking() does not acquire this monitor. Prove BLOCKED at real reserve,
         // not merely that a worker exists. No join or session.wait() inside this gate.
         synchronized (f.session) {
            f.startCaller();
            f.awaitRealReserveBlock();
            if (cancel) {
               setup(System.nanoTime() < f.deadline, "reserve cancellation gate expired");
               f.client.c();
               setup(System.nanoTime() < f.deadline, "reserve cancellation release was not predeadline");
            } else {
               awaitOriginalDeadline(f.deadline);
            }
         }
         f.awaitCaller(cancel);
         f.assertAdapterHealthy();
         var receipt = f.settledReceipt(); // Legal, forced ordinal-1 reserve AND settlement first.
         var checks = new Failures();
         // FIRST desired behavior assertion: old cancellation may legitimately return OBSERVED
         // as an actual outcome of the defect. Do not turn that into a setup prerequisite.
         checks.run(() -> assertEquals((cancel ? "cancelled" : "expired")
            + " reserved request must not enter http.execute", 0, f.adapter.entries.get()));
         checks.run(() -> assertEquals("reserved temporal rejection must not delegate", 0, f.adapter.delegations.get()));
         f.checkNegative(checks, receipt, cancel);
         checks.rethrow();
      }
   }

   private void outboundBoundary(boolean cancel) throws Exception {
      try (var f = new Fixture(temp.newFolder().toPath())) {
         f.open(true);
         f.startCaller();
         setup(f.adapter.entered.await(2, TimeUnit.SECONDS), "adapter entry was not reached in time");
         setup(f.adapter.entryNanos.get() > 0 && f.adapter.entryNanos.get() < f.deadline,
            "adapter entry must precede unchanged deadline");
         // No session monitor held. This gate is AFTER any prospective pre-execute check.
         f.assertReservedPrefix();
         setup(f.adapter.delegations.get() == 0 && f.adapter.originalFuture.get() == null,
            "gated adapter delegated before release");
         if (cancel) {
            setup(System.nanoTime() < f.deadline, "outbound cancellation gate expired");
            f.client.c(); // active assignment has not occurred while execute is gated.
            setup(System.nanoTime() < f.deadline, "outbound cancellation release was not predeadline");
         } else {
            awaitOriginalDeadline(f.deadline);
         }
         f.adapter.release.countDown();
         f.awaitCaller(cancel);
         f.assertAdapterHealthy();
         setup(f.adapter.entries.get() == 1 && f.adapter.delegations.get() == 1,
            "final-gate execution requires exactly one entry and real delegation");
         f.assertSameFuture();
         var receipt = f.settledReceipt();
         // A later caller DEADLINE must NOT launder an unrelated exceptional HTTP completion.
         // Qualification is specific to THIS negative request; the positive control is insufficient.
         f.qualifyActualOutboundOutcome(receipt, cancel);
         var checks = new Failures();
         f.checkNegative(checks, receipt, cancel);
         checks.rethrow();
      }
   }

   private static void awaitOriginalDeadline(long deadline) throws InterruptedException {
      var independent = new CountDownLatch(1);
      long remaining;
      while ((remaining = deadline - System.nanoTime()) > 0) {
         independent.await(remaining, TimeUnit.NANOSECONDS); // Does not release the session monitor.
      }
      setup(System.nanoTime() >= deadline, "original deadline did not pass");
   }

   private enum Outcome {
      NOT_AWAITED, SUCCESS, EXECUTION_EXCEPTION, FUTURE_CANCELLED, WAIT_TIMEOUT, INTERRUPTED, DELEGATE_THROW
   }

   /** Only scheduling/counting around the original already-started client; no wrapped arguments. */
   private static final class Adapter extends CloseableHttpAsyncClient {
      final CloseableHttpAsyncClient delegate;
      final boolean gated;
      final AtomicInteger entries = new AtomicInteger(), delegations = new AtomicInteger();
      final AtomicLong entryNanos = new AtomicLong();
      final CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
      final AtomicReference<Future<?>> originalFuture = new AtomicReference<>(), returnedFuture = new AtomicReference<>();
      final AtomicReference<Throwable> failure = new AtomicReference<>();
      final AtomicReference<Outcome> outcome = new AtomicReference<>(Outcome.NOT_AWAITED);
      final AtomicReference<Object> terminalValue = new AtomicReference<>();
      final AtomicReference<ExecutionException> executionFailure = new AtomicReference<>();
      final AtomicReference<List<Throwable>> completeCauseChain = new AtomicReference<>(List.of());

      Adapter(CloseableHttpAsyncClient delegate, boolean gated) { this.delegate = delegate; this.gated = gated; }

      @Override protected <T> Future<T> doExecute(HttpHost target, AsyncRequestProducer producer,
            AsyncResponseConsumer<T> consumer, HandlerFactory<AsyncPushConsumer> pushHandlers,
            HttpContext context, FutureCallback<T> callback) {
         entries.incrementAndGet();
         entryNanos.compareAndSet(0, System.nanoTime());
         entered.countDown();
         if (gated) {
            try {
               if (!release.await(10, TimeUnit.SECONDS)) {
                  var error = new IllegalStateException("INFRASTRUCTURE/SETUP: adapter release wait timed out");
                  failure.compareAndSet(null, error);
                  throw error;
               }
            } catch (InterruptedException error) {
               failure.compareAndSet(null, error);
               Thread.currentThread().interrupt();
               throw new IllegalStateException("INFRASTRUCTURE/SETUP: adapter gate interrupted", error);
            }
         }
         Future<T> actual;
         try {
            delegations.incrementAndGet();
            actual = delegate.execute(target, producer, consumer, pushHandlers, context, callback);
            originalFuture.set(actual);
         } catch (RuntimeException | Error error) {
            outcome.set(Outcome.DELEGATE_THROW);
            failure.compareAndSet(null, error);
            throw error;
         }
         if (gated) {
            try {
               terminalValue.set(actual.get(5, TimeUnit.SECONDS));
               outcome.set(Outcome.SUCCESS);
            } catch (ExecutionException error) {
               executionFailure.set(error);
               outcome.set(Outcome.EXECUTION_EXCEPTION);
               try { completeCauseChain.set(causeChain(error)); }
               catch (Throwable recordingError) { failure.compareAndSet(null, recordingError); }
               // Return the SAME exceptional Future, not an exception substituted for execute().
            } catch (CancellationException error) {
               outcome.set(Outcome.FUTURE_CANCELLED);
               failure.compareAndSet(null, error);
            } catch (TimeoutException error) {
               outcome.set(Outcome.WAIT_TIMEOUT);
               failure.compareAndSet(null, error);
            } catch (InterruptedException error) {
               outcome.set(Outcome.INTERRUPTED);
               failure.compareAndSet(null, error);
               Thread.currentThread().interrupt();
            }
         }
         returnedFuture.set(actual);
         return actual;
      }

      @Override public void start() { delegate.start(); }
      @Override public IOReactorStatus getStatus() { return delegate.getStatus(); }
      @Override public void awaitShutdown(TimeValue wait) throws InterruptedException { delegate.awaitShutdown(wait); }
      @Override public void initiateShutdown() { delegate.initiateShutdown(); }
      @Override public void register(String host, String pattern, Supplier<AsyncPushConsumer> supplier) {
         delegate.register(host, pattern, supplier);
      }
      @Override public void close() throws IOException { delegate.close(); }
      @Override public void close(CloseMode mode) { delegate.close(mode); }
   }

   private static final class Fixture implements AutoCloseable {
      final Path root;
      final AtomicInteger calls = new AtomicInteger(), validCalls = new AtomicInteger(), sentCalls = new AtomicInteger();
      final AtomicReference<Throwable> handlerFailure = new AtomicReference<>(), callerFailure = new AtomicReference<>();
      final AtomicReference<LlmResponse> response = new AtomicReference<>();
      final AtomicLong completedNanos = new AtomicLong();
      final CountDownLatch callerDone = new CountDownLatch(1), handlerDone = new CountDownLatch(1);
      HttpServer server;
      ScheduledThreadPoolExecutor executor;
      ControlledEvaluationConfig config;
      ControlledEvaluationSession session;
      ControlledEvaluationSession.Slot slot;
      ControlledEvaluationTransport client;
      Adapter adapter;
      Thread caller;
      long deadline;
      boolean httpClosed, serverStopped, executorStopped, sessionClosed;

      Fixture(Path root) { this.root = root; }

      void open(boolean gated) throws Exception {
         // Initialization is inside the outer try-with-resources so partial setup is also cleaned.
         executor = new ScheduledThreadPoolExecutor(2);
         executor.setRemoveOnCancelPolicy(true);
         server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
         server.setExecutor(executor);
         server.createContext("/", this::handle);
         server.start();
         config = ControlledEvaluationConfig.loopback(server.getAddress().getPort());
         session = ControlledEvaluationSession.open(root, config.identity());
         slot = session.begin("answered-question", "baseline");
         client = new ControlledEvaluationTransport(session, slot, config, TIMEOUT_MILLIS);
         Field clock = ControlledEvaluationTransport.class.getDeclaredField("deadline");
         clock.setAccessible(true);
         deadline = clock.getLong(client); // Read-only: never reset/write/extend this deadline.
         Field http = ControlledEvaluationTransport.class.getDeclaredField("http");
         http.setAccessible(true);
         var original = (CloseableHttpAsyncClient) http.get(client);
         // The real constructor already called start(); do not rebuild/restart its reactor here.
         // Reactor thread scheduling need not have published ACTIVE at this exact instant.
         setup(original != null, "missing original already-started Apache client");
         adapter = new Adapter(original, gated);
         http.set(client, adapter); // Only this instance; before caller thread publication/start.
         setup(http.get(client) == adapter, "instance HTTP adapter was not installed");
         setup(deadline - System.nanoTime() > TimeUnit.SECONDS.toNanos(2), "fixture setup consumed deadline");
      }

      void startCaller() {
         setup(caller == null, "fixture allows one caller only");
         caller = new Thread(() -> {
            try { response.set(client.a(List.of(LlmMessage.user("fixture")), "fixture", null)); }
            catch (Throwable error) { callerFailure.set(error); }
            finally { completedNanos.set(System.nanoTime()); callerDone.countDown(); }
         }, "controlled-dispatch-deadline-caller");
         caller.start();
      }

      void awaitCaller(boolean requirePredeadline) throws InterruptedException {
         setup(callerDone.await(JOIN_SECONDS, TimeUnit.SECONDS), "caller completion timed out");
         caller.join(TimeUnit.SECONDS.toMillis(2));
         setup(!caller.isAlive(), "caller survived bounded join");
         if (requirePredeadline) setup(completedNanos.get() > 0 && completedNanos.get() < deadline,
            "cancellation isolation failed: caller completed at/after deadline");
      }

      void awaitRealReserveBlock() throws InterruptedException, IOException {
         var bean = ManagementFactory.getThreadMXBean();
         long bound = Math.min(deadline, System.nanoTime() + TimeUnit.SECONDS.toNanos(2));
         while (System.nanoTime() < bound) {
            ThreadInfo info = bean.getThreadInfo(caller.getId(), 64);
            long observed = System.nanoTime();
            if (info != null && info.getThreadState() == Thread.State.BLOCKED
                  && info.getLockOwnerId() == Thread.currentThread().getId()
                  && info.getLockInfo() != null
                  && info.getLockInfo().getClassName().equals(ControlledEvaluationSession.class.getName())
                  && info.getLockInfo().getIdentityHashCode() == System.identityHashCode(session)
                  && java.util.Arrays.stream(info.getStackTrace()).anyMatch(frame ->
                     frame.getClassName().equals(ControlledEvaluationSession.class.getName())
                        && frame.getMethodName().equals("reserve"))) {
               setup(observed < deadline, "real reserve monitor observed after deadline");
               setup(adapter.entries.get() == 0, "execute preceded real reserve acquisition");
               assertJournalTypes(journal(root), List.of("HEADER", "BEGIN"));
               return;
            }
            if (Thread.interrupted()) throw new InterruptedException("reserve monitor observation interrupted");
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
         }
         throw infrastructure("did not prove predeadline BLOCKED at real reserve on this session/controller", callerFailure.get());
      }

      void assertAdapterHealthy() {
         setup(adapter.failure.get() == null, "adapter failed with outcome " + adapter.outcome.get(), adapter.failure.get());
      }

      void assertSameFuture() {
         setup(adapter.originalFuture.get() != null, "missing genuine delegate Future");
         setup(adapter.originalFuture.get() == adapter.returnedFuture.get(), "adapter changed Future identity");
         setup(adapter.originalFuture.get().isDone(), "gated delegate Future is not terminal");
         setup(!adapter.originalFuture.get().isCancelled(), "bare Future cancellation is not causal outbound evidence");
      }

      void assertReservedPrefix() throws IOException {
         var events = journal(root);
         assertJournalTypes(events, List.of("HEADER", "BEGIN", "RESERVE"));
         assertReservation(events);
         setup(session.attempts() == 1 && session.transport(slot).size() == 1,
            "expected one real reserved attempt");
         setup(!session.transport(slot).getFirst().containsKey("receipt"), "SETTLE appeared before adapter release");
         setup(!Files.exists(root.resolve("transport/1.json")), "receipt appeared before adapter release");
      }

      void assertReservation(List<Map<String, Object>> events) {
         setup(config.identity().equals(events.getFirst().get("identity")), "HEADER identity mismatch");
         setup("controlled-cohort-v1".equals(events.getFirst().get("version")), "HEADER version mismatch");
         setup(slot.key().equals(events.get(1).get("slot")), "BEGIN slot mismatch");
         var reserve = events.get(2);
         setup(Integer.valueOf(1).equals(reserve.get("ordinal")) && slot.key().equals(reserve.get("slot")),
            "RESERVE ordinal/slot mismatch");
         for (String field : List.of("requestDigest", "systemPromptDigest", "messagesDigest"))
            setup(reserve.get(field) instanceof String digest && digest.matches("[a-f0-9]{64}"), "invalid RESERVE " + field);
         setup(Sha256.a("fixture").equals(reserve.get("systemPromptDigest")), "RESERVE system digest mismatch");
         var hostMessage = new LinkedHashMap<String, Object>();
         hostMessage.put("role", "user"); hostMessage.put("text", "fixture");
         setup(Sha256.a(Json.of(List.of(hostMessage)).toString()).equals(reserve.get("messagesDigest")),
            "RESERVE host-message digest mismatch");
         setup(Boolean.FALSE.equals(reserve.get("imageDelivered")), "unexpected image reservation");
      }

      Map<String, Object> settledReceipt() throws IOException {
         var events = journal(root);
         assertJournalTypes(events, List.of("HEADER", "BEGIN", "RESERVE", "SETTLE"));
         assertReservation(events);
         var reserve = events.get(2); var settle = events.get(3);
         setup(session.attempts() == 1, "settlement did not retain exactly one spent reservation");
         var attempts = session.transport(slot);
         setup(attempts.size() == 1 && attempts.getFirst().containsKey("receipt"), "missing authentic ordinal-1 receipt");
         var receipt = object(attempts.getFirst().get("receipt"));
         String retained = BehaviorScenarioRunner.read(root, "transport/1.json");
         setup(receipt.equals(object(BehaviorScenarioRunner.parse(retained))), "in-memory/retained receipt mismatch");
         setup(Sha256.a(retained).equals(settle.get("receiptDigest")), "SETTLE receipt digest mismatch");
         setup("transport/1.json".equals(settle.get("receiptPath")), "SETTLE receipt path mismatch");
         setup(reserve.get("ordinal").equals(settle.get("ordinal")) && reserve.get("ordinal").equals(receipt.get("ordinal")),
            "RESERVE/SETTLE/receipt ordinal mismatch");
         setup(slot.key().equals(settle.get("slot")) && slot.scenario().equals(receipt.get("scenarioId"))
            && slot.mode().equals(receipt.get("mode")) && slot.runId().equals(receipt.get("stageRunId")),
            "RESERVE/SETTLE/receipt scenario/mode/stageRunId mismatch");
         setup(events.getFirst().get("identity").equals(receipt.get("identity")) && session.identity().equals(receipt.get("identity")),
            "reservation HEADER/receipt identity mismatch");
         setup(reserve.get("requestDigest").equals(receipt.get("requestDigest")), "reservation/receipt request digest mismatch");
         setup(Sha256.a(Json.of(receipt.get("request")).toString()).equals(receipt.get("requestDigest")),
            "receipt request content/digest mismatch");
         setup(receipt.get("status").equals(settle.get("status")), "receipt/SETTLE status mismatch");
         try (var files = Files.list(root.resolve("transport"))) {
            setup(files.map(p -> p.getFileName().toString()).toList().equals(List.of("1.json")), "extra transport receipts");
         }
         return receipt;
      }

      void qualifyActualOutboundOutcome(Map<String, Object> receipt, boolean cancel) throws Exception {
         if (adapter.outcome.get() == Outcome.SUCCESS) {
            assertValidOwnedSuccess(receipt);
            return;
         }
         ExecutionException actual = adapter.executionFailure.get();
         setup(adapter.outcome.get() == Outcome.EXECUTION_EXCEPTION && actual != null,
            "no qualifying real HTTP outcome: " + adapter.outcome.get());
         var chain = adapter.completeCauseChain.get();
         Class<?> temporal = cancel ? CancellationException.class : TimeoutException.class;
         // Exact, direct Apache wrapper and ordinary temporal cause; no root/message heuristics.
         boolean exact = chain.size() == 3 && chain.get(0) == actual
            && actual.getCause() == chain.get(1) && chain.get(1).getClass() == HttpException.class
            && chain.get(1).getCause() == chain.get(2) && chain.get(2).getClass() == temporal;
         boolean outboundOrigin = exact && java.util.Arrays.stream(chain.get(1).getStackTrace()).anyMatch(frame ->
            frame.getClassName().equals(ControlledEvaluationTransport.class.getName())
               && frame.getMethodName().startsWith("lambda$new$"));
         setup(outboundOrigin, "unrelated real-future exception chain cannot qualify as outbound temporal rejection: "
            + chain.stream().map(t -> t.getClass().getName()).toList(), actual);
      }

      void assertValidOwnedSuccess(Map<String, Object> receipt) throws Exception {
         setup(adapter.outcome.get() == Outcome.SUCCESS && adapter.terminalValue.get() == null,
            "expected real Void Future success");
         setup(handlerDone.await(2, TimeUnit.SECONDS), "successful Future lacked completed owned handler");
         setup(handlerFailure.get() == null, "owned handler failed", handlerFailure.get());
         setup(calls.get() == 1 && validCalls.get() == 1 && sentCalls.get() == 1,
            "successful actual request lacked one valid, fully sent owned SSE");
         setup(Integer.valueOf(200).equals(receipt.get("httpStatus")), "successful Future did not retain HTTP 200");
         setup(WIRE.equals(receipt.get("wireResponse")), "actual request did not retain exact owned SSE");
         setup(Integer.valueOf(WIRE_BYTES.length).equals(receipt.get("wireBytes"))
            && Integer.valueOf(WIRE_BYTES.length).equals(receipt.get("wireBytesReceived")), "actual SSE byte counts mismatch");
         setup(Sha256.a(WIRE_BYTES).equals(receipt.get("wireBytesDigest"))
            && Sha256.a(WIRE).equals(receipt.get("wireResponseDigest")), "actual SSE wire digests mismatch");
         // Future<Void>.get()==null alone says nothing about HTTP status/auth/framing/decoding.
         LlmResponse decoded;
         try { decoded = ControlledEvaluationTransport.validateDisabledWire((String) receipt.get("wireResponse")); }
         catch (RuntimeException error) { throw infrastructure("actual owned SSE failed strict decoding", error); }
         setup(TEXT.equals(decoded.text()) && "end_turn".equals(decoded.rawFinishReason())
            && ControlledEvaluationConfig.MODEL.equals(decoded.model()) && decoded.inputTokens() == 17
            && decoded.outputTokens() == 19 && decoded.cacheReadTokens() == 2, "strictly decoded actual SSE mismatch");
      }

      void checkNegative(Failures checks, Map<String, Object> receipt, boolean cancel) {
         checks.run(() -> assertEquals("temporal rejection must precede accepted outbound observer", 0, receipt.get("dispatches")));
         checks.run(() -> assertEquals("temporal request must not be observed outbound", false, receipt.get("requestObserved")));
         // Execute the additional public call while the original transport is still open.
         checks.run(this::assertNoRetry);
         checks.run(this::quiesceHttpAndServer);
         checks.run(() -> {
            setup(httpClosed && serverStopped && executorStopped, "server-zero was not evaluated after shutdown");
            assertEquals("temporal request must not reach owned server", 0, calls.get());
         });
         checks.run(() -> assertNull("temporal failure must not return a response", response.get()));
         checks.run(() -> {
            assertNotNull("temporal call must fail", callerFailure.get());
            assertTrue("temporal call must return controlled transport failure, not an infrastructure Throwable",
               callerFailure.get() instanceof IllegalStateException
                  && callerFailure.get().getMessage().startsWith("controlled transport failed: TRANSPORT_FAILURE"));
         });
         checks.run(() -> assertEquals("TRANSPORT_FAILURE", receipt.get("status")));
         checks.run(() -> assertEquals(cancel ? "CANCELLED" : "DEADLINE", receipt.get("errorKind")));
         checks.run(() -> assertEquals("UNCERTAIN_SPENT_DO_NOT_REPLAY", receipt.get("settlement")));
         checks.run(() -> assertFalse("no decoded response may be published", receipt.containsKey("response")));
         checks.run(() -> assertFalse("no decoded response digest may be published", receipt.containsKey("responseDigest")));
         checks.run(this::assertUnfinishedReopenRejected);
         checks.run(() -> setup(handlerFailure.get() == null, "owned handler failure", handlerFailure.get()));
      }

      void assertNoRetry() throws IOException {
         String beforeJournal = BehaviorScenarioRunner.read(root, "journal.jsonl");
         String beforeReceipt = BehaviorScenarioRunner.read(root, "transport/1.json");
         var beforeAttempts = session.transport(slot);
         int entries = adapter.entries.get(), delegated = adapter.delegations.get(), serverCalls = calls.get();
         assertThrows("additional a() must reject without another reservation/dispatch", RuntimeException.class,
            () -> client.a(List.of(LlmMessage.user("again")), "fixture", null));
         assertEquals(beforeJournal, BehaviorScenarioRunner.read(root, "journal.jsonl"));
         assertEquals(beforeReceipt, BehaviorScenarioRunner.read(root, "transport/1.json"));
         assertEquals(1, session.attempts());
         assertEquals(beforeAttempts, session.transport(slot));
         assertEquals(entries, adapter.entries.get()); assertEquals(delegated, adapter.delegations.get());
         assertEquals(serverCalls, calls.get());
      }

      void assertUnfinishedReopenRejected() {
         setup(caller == null || !caller.isAlive(), "must not close session during reservation/settlement");
         session.close(); sessionClosed = true;
         ControlledEvaluationSession unexpectedlyOpened = null;
         IllegalStateException rejection = null;
         try { unexpectedlyOpened = ControlledEvaluationSession.open(root, config.identity()); }
         catch (IllegalStateException error) { rejection = error; }
         finally { if (unexpectedlyOpened != null) unexpectedlyOpened.close(); }
         assertNotNull("unfinished spent session must reject writable reopen", rejection);
         assertEquals("cohort locked, interrupted, stopped or inconsistent; no replay permitted", rejection.getMessage());
      }

      void handle(HttpExchange exchange) {
         ScheduledFuture<?> watchdog = null;
         try {
            setup(calls.incrementAndGet() == 1, "unexpected additional owned HTTP request");
            // Bound bytes AND elapsed handler I/O. The executor owns two threads: handler + watchdog.
            watchdog = executor.schedule(() -> {
               handlerFailure.compareAndSet(null, infrastructure("owned handler I/O exceeded five seconds", null));
               exchange.close();
            }, 5, TimeUnit.SECONDS);
            setup("POST".equals(exchange.getRequestMethod()), "owned request method mismatch");
            setup("/anthropic/v1/messages".equals(exchange.getRequestURI().getRawPath())
               && exchange.getRequestURI().getRawQuery() == null, "owned request path mismatch");
            var headers = exchange.getRequestHeaders();
            setup(List.of(config.secret()).equals(headers.get("x-api-key")), "owned API-key header mismatch");
            setup(List.of("2023-06-01").equals(headers.get("anthropic-version")), "owned version header mismatch");
            setup(List.of("text/event-stream").equals(headers.get("Accept")), "owned Accept header mismatch");
            setup(headers.getFirst("Content-Type") != null
               && headers.getFirst("Content-Type").startsWith("application/json"), "owned content type mismatch");
            for (String forbidden : List.of("Authorization", "Proxy-Authorization", "Cookie"))
               setup(!headers.containsKey(forbidden), "unexpected owned credential/cookie header");
            var events = journal(root);
            assertJournalTypes(events, List.of("HEADER", "BEGIN", "RESERVE"));
            assertReservation(events); // Must preexist the actual HTTP request.
            byte[] bytes = exchange.getRequestBody().readNBytes(16385);
            setup(bytes.length > 0 && bytes.length <= 16384, "owned request byte bound");
            String raw = StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString();
            var body = object(BehaviorScenarioRunner.parse(raw));
            setup(body.equals(Map.of("model", ControlledEvaluationConfig.MODEL, "max_tokens", 2048, "stream", true,
               "system", List.of(Map.of("type", "text", "text", "fixture", "cache_control", Map.of("type", "ephemeral"))),
               "messages", List.of(Map.of("role", "user", "content", "fixture")))), "owned request body mismatch");
            setup(Sha256.a(raw).equals(events.get(2).get("requestDigest")), "actual body did not match prior RESERVE");
            validCalls.incrementAndGet();
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, WIRE_BYTES.length);
            exchange.getResponseBody().write(WIRE_BYTES);
            sentCalls.incrementAndGet();
         } catch (Throwable error) {
            handlerFailure.compareAndSet(null, error);
         } finally {
            if (watchdog != null) watchdog.cancel(false);
            try { exchange.close(); }
            catch (Throwable error) { handlerFailure.compareAndSet(null, error); }
            handlerDone.countDown();
         }
      }

      void closeHttp() {
         if (client != null && !httpClosed) { client.close(); httpClosed = true; }
      }

      void stopServer() {
         if (server != null && !serverStopped) { server.stop(0); serverStopped = true; }
      }

      void stopExecutor() throws InterruptedException {
         if (executor != null && !executorStopped) {
            executor.shutdownNow();
            setup(executor.awaitTermination(5, TimeUnit.SECONDS), "owned server executor survived shutdown");
            executorStopped = true;
         }
      }

      void quiesceHttpAndServer() throws Exception {
         var failures = new Failures();
         failures.run(this::closeHttp);
         failures.run(this::stopServer);
         failures.run(this::stopExecutor);
         failures.rethrow();
      }

      @Override public void close() throws Exception {
         // Every cleanup is independent: an earlier failure must not skip later cleanup.
         var failures = new Failures();
         failures.run(() -> { if (adapter != null) adapter.release.countDown(); });
         failures.run(() -> {
            if (adapter != null) {
               Future<?> actual = adapter.originalFuture.get();
               if (actual != null && !actual.isDone()) actual.cancel(true);
            }
         });
         failures.run(() -> { if (client != null) client.c(); });
         failures.run(this::closeHttp); // Real close removes the transport's logging filter.
         failures.run(() -> { if (!httpClosed && adapter != null) adapter.delegate.close(CloseMode.IMMEDIATE); });
         failures.run(this::stopServer);
         failures.run(this::stopExecutor);
         failures.run(() -> {
            if (caller != null) {
               caller.join(TimeUnit.SECONDS.toMillis(JOIN_SECONDS));
               if (caller.isAlive()) { caller.interrupt(); caller.join(TimeUnit.SECONDS.toMillis(2)); }
               setup(!caller.isAlive(), "caller survived all bounded cleanup joins");
            }
         });
         failures.run(() -> {
            setup(caller == null || !caller.isAlive(), "refusing session close while caller can reserve/settle");
            if (session != null && !sessionClosed) { session.close(); sessionClosed = true; }
         });
         failures.run(() -> setup(handlerFailure.get() == null, "owned server-thread assertion/I/O failure", handlerFailure.get()));
         failures.rethrow();
      }
   }

   private static List<Map<String, Object>> journal(Path root) throws IOException {
      String text = BehaviorScenarioRunner.read(root, "journal.jsonl");
      setup(text.endsWith("\n"), "journal has incomplete final event");
      var events = new ArrayList<Map<String, Object>>();
      String previous = "GENESIS";
      for (String line : text.lines().toList()) {
         var event = object(BehaviorScenarioRunner.parse(line));
         var unsigned = new LinkedHashMap<>(event); Object hash = unsigned.remove("hash");
         setup(Sha256.a(Json.of(unsigned).toString()).equals(hash) && previous.equals(event.get("previous")),
            "journal event hash/chain mismatch");
         setup(Integer.valueOf(events.size() + 1).equals(event.get("sequence")), "journal sequence mismatch");
         Instant.parse((String) event.get("at"));
         events.add(event); previous = (String) hash;
      }
      return events;
   }

   private static void assertJournalTypes(List<Map<String, Object>> events, List<String> expected) {
      setup(events.stream().map(e -> e.get("type")).toList().equals(expected), "unexpected durable journal event sequence");
   }

   private static Map<String, Object> object(Object value) { return BehaviorScenarioRunner.object(value); }

   private static List<Throwable> causeChain(Throwable error) {
      var result = new ArrayList<Throwable>();
      Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
      for (Throwable next = error; next != null; next = next.getCause()) {
         setup(result.size() < 32 && seen.add(next), "cyclic/overlong real exception cause chain");
         result.add(next);
      }
      return List.copyOf(result);
   }

   private static AssertionError infrastructure(String message, Throwable cause) {
      return new AssertionError("INFRASTRUCTURE/SETUP: " + message, cause);
   }
   private static void setup(boolean condition, String message) { setup(condition, message, null); }
   private static void setup(boolean condition, String message, Throwable cause) {
      if (!condition) throw infrastructure(message, cause);
   }
   @FunctionalInterface private interface Checked { void run() throws Exception; }

   /** Preserve the first behavioral boundary while still checking accounting and all cleanup. */
   private static final class Failures {
      private Throwable first;
      void run(Checked action) {
         try { action.run(); }
         catch (Throwable error) {
            if (first == null) first = error;
            else if (first != error) first.addSuppressed(error);
         }
      }
      void rethrow() throws Exception {
         if (first instanceof Error error) throw error;
         if (first instanceof Exception error) throw error;
         if (first != null) throw new AssertionError(first);
      }
   }
}
