package io.karatelabs.ext.testflow.execution;

import io.karatelabs.common.Json;
import io.karatelabs.ext.testflow.core.FlowStore;
import io.karatelabs.ext.testflow.core.Workspace;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.regex.Pattern;

/**
 * Workspace/flow-scoped durable ledger for digest-keyed formal product-red confirmations.
 *
 * <p>Reservation and settlement are serialized through the same in-process + workspace file lock
 * used by {@link FlowStore}, so two callers or two ledger instances cannot reserve one exact
 * {@link FormalEligibilityKey} concurrently. State is persisted atomically at
 * {@code execution/confirmation-ledger.json}, which keeps it durable across ledger instances and
 * processes.</p>
 *
 * <p>One settled terminal formal confirmation run (green or red) consumes the exact key. Only the
 * same token's genuinely unsettled infrastructure interruption releases the reservation. A
 * settled non-confirmation is intentionally fail-closed: it does not release the key, so it cannot
 * be used to fish for a later green. A repaired source/assertion digest creates a different key;
 * this ledger never resets Task 6's shared repair/retry budget.</p>
 *
 * <p><b>Crash-left reservations:</b> a process that dies between {@link #tryConsume} and
 * {@link #settle}/{@link #release} leaves a {@code RESERVED} entry. That key remains conservatively
 * blocked for every later caller; there is no automatic timeout or silent reclaim. Recovery is an
 * explicit operator action on the persisted ledger, never an execution-path guess.</p>
 */
public final class ConfirmationLedger {

   public static final String SCHEMA = "karate-test-flow-confirmation-ledger/v1";
   public static final String LEDGER = "execution/confirmation-ledger.json";

   private static final Pattern DIGEST = Pattern.compile("[0-9a-f]{64}");

   private final Workspace workspace;

   public ConfirmationLedger(Workspace workspace) {
      this.workspace = Objects.requireNonNull(workspace, "workspace");
   }

   /**
    * Atomically reserves the exact key for one confirmation run.
    *
    * @throws ConfirmationConsumedException when the key is already consumed, or another
    *     reservation for the same key is in flight
    */
   public ConfirmationToken tryConsume(FormalEligibilityKey key, String authoringRunId) {
      Objects.requireNonNull(key, "key");
      return locked(() -> {
         LedgerState state = load();
         if (state.hasConsumed(key)) {
            throw new ConfirmationConsumedException(
               "the product-red confirmation key is already consumed", key);
         }
         if (state.hasReserved(key)) {
            throw new ConfirmationConsumedException(
               "another confirmation reservation for the same key is in progress", key);
         }
         ConfirmationToken token = new ConfirmationToken(workspace.flowId(), key,
            UUID.randomUUID().toString(), authoringRunId);
         state.add(Entry.reserved(token));
         persist(state);
         return token;
      });
   }

   /**
    * Settles the reservation with the raw run record. A settled terminal passed/failed formal
    * confirmation consumes the key; an unsettled record releases only this token's reservation.
    */
   public void settle(ConfirmationToken token, RunRecord record) {
      Objects.requireNonNull(token, "token");
      Objects.requireNonNull(record, "record");
      if (!SuiteRequest.ORIGIN_FORMAL.equals(record.origin()) || record.dryRun()) {
         throw new IllegalArgumentException(
            "only a non-dry formal run can settle a product-red confirmation");
      }
      if (!token.key().sourceDigest().equals(record.sourceDigest())) {
         throw new IllegalArgumentException(
            "the run source digest does not match the reserved confirmation key");
      }
      locked(() -> {
         validateToken(token);
         LedgerState state = load();
         Entry entry = state.requireReserved(token);
         if (record.terminal()) {
            entry.state = State.CONSUMED;
            entry.reason = "settled-terminal-confirmation";
         } else if (!record.settled()) {
            entry.state = State.RELEASED;
            entry.reason = "unsettled-infrastructure-interruption";
         } else {
            entry.state = State.CONSUMED;
            entry.reason = "settled-non-confirmation";
         }
         entry.runId = record.runId();
         entry.terminalStatus = record.terminalStatus();
         entry.settled = record.settled();
         entry.updatedAt = Instant.now().toString();
         persist(state);
         return null;
      });
   }

   /**
    * Releases one reservation after the execution boundary itself threw before producing a run
    * record. This is the caller-owned interruption path; it never consumes or fabricates a result.
    */
   public void release(ConfirmationToken token) {
      Objects.requireNonNull(token, "token");
      locked(() -> {
         validateToken(token);
         LedgerState state = load();
         Entry entry = state.requireReserved(token);
         entry.state = State.RELEASED;
         entry.reason = "execution-boundary-interruption";
         entry.updatedAt = Instant.now().toString();
         persist(state);
         return null;
      });
   }

   /** Read-only diagnostic: true when a settled terminal confirmation consumed the exact key. */
   public boolean consumed(FormalEligibilityKey key) {
      Objects.requireNonNull(key, "key");
      return locked(() -> load().hasConsumed(key));
   }

   /** Execution-owner reconciliation only; reservations and nonterminal settlements grant no reuse. */
   String consumedTerminalRunId(FormalEligibilityKey key) {
      return locked(() -> load().entries.stream().filter(entry -> entry.key().equals(key)
         && entry.state == State.CONSUMED && entry.settled
         && (RunEvidence.STATUS_PASSED.equals(entry.terminalStatus) || RunEvidence.STATUS_FAILED.equals(entry.terminalStatus)))
         .map(entry -> entry.runId).findFirst().orElse(""));
   }

   private void validateToken(ConfirmationToken token) {
      if (!workspace.flowId().equals(token.flowId())) {
         throw new IllegalArgumentException("the confirmation token belongs to flow "
            + token.flowId() + ", not " + workspace.flowId());
      }
   }

   private LedgerState load() {
      Path path = workspace.resolve(LEDGER);
      LedgerState state = new LedgerState();
      if (!Files.isRegularFile(path)) {
         return state;
      }
      Map<String, Object> root;
      try {
         Object parsed = Json.parseStrict(Files.readString(path, StandardCharsets.UTF_8));
         if (!(parsed instanceof Map<?, ?> map)) {
            throw new IllegalStateException("confirmation ledger is not a JSON object: " + path);
         }
         root = new LinkedHashMap<>();
         map.forEach((key, value) -> root.put(String.valueOf(key), value));
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read confirmation ledger: " + path, e);
      }
      if (!SCHEMA.equals(root.get("schema"))) {
         throw new IllegalStateException("unsupported confirmation ledger schema: "
            + root.get("schema"));
      }
      if (!workspace.flowId().equals(root.get("flowId"))) {
         throw new IllegalStateException("confirmation ledger belongs to flow "
            + root.get("flowId") + ", not " + workspace.flowId());
      }
      Object rawEntries = root.get("entries");
      if (rawEntries == null) {
         throw new IllegalStateException(
            "confirmation ledger is missing its entries array; refusing to treat corrupt state "
               + "as an empty ledger");
      }
      if (!(rawEntries instanceof List<?> entries)) {
         throw new IllegalStateException("confirmation ledger entries must be an array");
      }
      for (Object raw : entries) {
         if (!(raw instanceof Map<?, ?> map)) {
            throw new IllegalStateException("confirmation ledger contains a non-object entry");
         }
         state.entries.add(Entry.fromMap(map));
      }
      return state;
   }

   private void persist(LedgerState state) {
      Map<String, Object> root = new LinkedHashMap<>();
      root.put("schema", SCHEMA);
      root.put("flowId", workspace.flowId());
      root.put("updatedAt", Instant.now().toString());
      List<Map<String, Object>> entries = new ArrayList<>();
      for (Entry entry : state.entries) {
         entries.add(entry.toMap());
      }
      root.put("entries", entries);
      byte[] bytes = (Json.of(root).toStringPretty() + "\n").getBytes(StandardCharsets.UTF_8);
      workspace.replaceAtomic(LEDGER, bytes);
   }

   private <T> T locked(Callable<T> action) {
      try {
         return new FlowStore(workspace).withLock(action);
      } catch (RuntimeException e) {
         throw e;
      } catch (Exception e) {
         throw new IllegalStateException("confirmation ledger operation failed", e);
      }
   }

   private enum State {
      RESERVED,
      CONSUMED,
      RELEASED;

      static State from(String value) {
         for (State state : values()) {
            if (state.name().equals(value)) {
               return state;
            }
         }
         throw new IllegalStateException("unknown confirmation ledger state: " + value);
      }
   }

   private static final class LedgerState {

      private final List<Entry> entries = new ArrayList<>();

      void add(Entry entry) {
         entries.add(entry);
      }

      boolean hasConsumed(FormalEligibilityKey key) {
         for (Entry entry : entries) {
            if (entry.key().equals(key) && entry.state == State.CONSUMED) {
               return true;
            }
         }
         return false;
      }

      boolean hasReserved(FormalEligibilityKey key) {
         for (Entry entry : entries) {
            if (entry.key().equals(key) && entry.state == State.RESERVED) {
               return true;
            }
         }
         return false;
      }

      Entry requireReserved(ConfirmationToken token) {
         for (Entry entry : entries) {
            if (entry.tokenId.equals(token.tokenId()) && entry.key().equals(token.key())) {
               if (entry.state != State.RESERVED) {
                  throw new IllegalStateException("confirmation token is no longer reserved: "
                     + token.tokenId());
               }
               return entry;
            }
         }
         throw new IllegalStateException("unknown confirmation token: " + token.tokenId());
      }
   }

   private static final class Entry {

      private String caseId;
      private String approvedCaseDigest;
      private String sourceDigest;
      private String assertionIdsDigest;
      private String tokenId;
      private String authoringRunId;
      private State state;
      private String reason;
      private String runId;
      private String terminalStatus;
      private boolean settled;
      private String updatedAt;

      static Entry reserved(ConfirmationToken token) {
         Entry entry = new Entry();
         entry.caseId = token.key().caseId();
         entry.approvedCaseDigest = token.key().approvedCaseDigest();
         entry.sourceDigest = token.key().sourceDigest();
         entry.assertionIdsDigest = token.key().assertionIdsDigest();
         entry.tokenId = token.tokenId();
         entry.authoringRunId = token.authoringRunId();
         entry.state = State.RESERVED;
         entry.reason = "reserved";
         entry.runId = "";
         entry.terminalStatus = "";
         entry.settled = false;
         entry.updatedAt = Instant.now().toString();
         return entry;
      }

      static Entry fromMap(Map<?, ?> map) {
         Entry entry = new Entry();
         entry.caseId = required("caseId", map.get("caseId"));
         entry.approvedCaseDigest = digest("approvedCaseDigest", map.get("approvedCaseDigest"));
         entry.sourceDigest = digest("sourceDigest", map.get("sourceDigest"));
         entry.assertionIdsDigest = digest("assertionIdsDigest", map.get("assertionIdsDigest"));
         entry.tokenId = required("tokenId", map.get("tokenId"));
         entry.authoringRunId = text(map.get("authoringRunId"));
         entry.state = State.from(required("state", map.get("state")));
         entry.reason = text(map.get("reason"));
         entry.runId = text(map.get("runId"));
         entry.terminalStatus = text(map.get("terminalStatus"));
         entry.settled = Boolean.TRUE.equals(map.get("settled"));
         entry.updatedAt = text(map.get("updatedAt"));
         return entry;
      }

      FormalEligibilityKey key() {
         return new FormalEligibilityKey(caseId, approvedCaseDigest, sourceDigest,
            assertionIdsDigest);
      }

      Map<String, Object> toMap() {
         Map<String, Object> map = new LinkedHashMap<>();
         map.put("caseId", caseId);
         map.put("approvedCaseDigest", approvedCaseDigest);
         map.put("sourceDigest", sourceDigest);
         map.put("assertionIdsDigest", assertionIdsDigest);
         map.put("tokenId", tokenId);
         map.put("authoringRunId", authoringRunId);
         map.put("state", state.name());
         map.put("reason", reason);
         map.put("runId", runId);
         map.put("terminalStatus", terminalStatus);
         map.put("settled", settled);
         map.put("updatedAt", updatedAt);
         return map;
      }

      private static String required(String name, Object value) {
         String text = text(value);
         if (text.isBlank()) {
            throw new IllegalStateException(
               "confirmation ledger entry is missing " + name);
         }
         return text;
      }

      private static String digest(String name, Object value) {
         String text = required(name, value);
         if (!DIGEST.matcher(text).matches()) {
            throw new IllegalStateException(
               "confirmation ledger " + name + " is not a SHA-256 digest");
         }
         return text;
      }

      private static String text(Object value) {
         return value == null ? "" : String.valueOf(value);
      }
   }
}
