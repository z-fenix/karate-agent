package io.karatelabs.ext.testflow.skills;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Single-writer, force-before-dispatch budget. No reservation is released or replayed. */
final class ControlledEvaluationSession implements AutoCloseable {
   record Slot(String scenario, String mode) {
      String key() { return scenario + "/" + mode; }
      String runId() { return mode + "-" + scenario; }
   }
   private static final String BUILD_DIGEST = buildDigest();
   private static String buildDigest() {
      Map<String, String> hashes = new java.util.TreeMap<>();
      for (Class<?> type : List.of(ControlledEvaluationSession.class, ControlledEvaluationConfig.class, ControlledEvaluationTransport.class,
         ControlledEvaluationCohort.class, SkillBehaviorEvaluationIT.class, BehaviorScenarioRunner.class,
         io.karatelabs.ext.testflow.stage.TestFlowStageRunner.class, io.karatelabs.ext.testflow.stage.StageContext.class,
         io.karatelabs.ext.agent.harness.AgentHarness.class, io.karatelabs.ext.agent.llm.providers.AnthropicLlmClient.class,
         io.karatelabs.ext.agent.llm.providers.BaseLlmClient.class, org.apache.hc.client5.http.impl.async.HttpAsyncClientBuilder.class))
         classDigests(type, hashes);
      hashes.put("evaluationInventory", BehaviorScenarioRunner.evaluationVersionDigest());
      return Sha256.a(Json.of(hashes).toString());
   }
   private static void classDigests(Class<?> type, Map<String, String> hashes) {
      try (var input = type.getResourceAsStream("/" + type.getName().replace('.', '/') + ".class")) {
         check(input != null); hashes.put(type.getName(), Sha256.a(input.readAllBytes()));
      } catch (IOException e) { throw new IllegalStateException("cannot bind evaluation implementation"); }
      for (Class<?> nested : type.getDeclaredClasses()) classDigests(nested, hashes);
   }
   private final Path root;
   private final Map<String, Object> identity;
   private FileChannel lockChannel, journal;
   private FileLock lock;
   private final Map<String, String> slots = new LinkedHashMap<>();
   private final Map<Integer, Map<String, Object>> reservations = new LinkedHashMap<>(), receipts = new LinkedHashMap<>();
   private final List<Map<String, Object>> records = new ArrayList<>();
   private int sequence;
   private String previous = "GENESIS";
   private boolean stopped;

   private ControlledEvaluationSession(Path root, Map<String, Object> identity) { this.root = root; this.identity = Map.copyOf(identity); }
   static ControlledEvaluationSession open(Path root, Map<String, Object> identity) { return open(root, identity, true); }
   static ControlledEvaluationSession inspect(Path root) {
      String journal = BehaviorScenarioRunner.read(root, "journal.jsonl");
      var header = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(journal.lines().findFirst().orElseThrow()));
      return open(root, BehaviorScenarioRunner.object(header.get("identity")), false);
   }
   private static ControlledEvaluationSession open(Path root, Map<String, Object> identity, boolean writable) {
      var session = new ControlledEvaluationSession(root.toAbsolutePath().normalize(), identity);
      try {
         Path lockPath = BehaviorScenarioRunner.confined(root, "cohort.lock");
         createDurableDirectories(lockPath.getParent());
         session.lockChannel = FileChannel.open(lockPath, StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
         session.lock = session.lockChannel.tryLock();
         check(session.lock != null);
         Path journalPath = BehaviorScenarioRunner.confined(root, "journal.jsonl");
         if (Files.exists(journalPath)) {
            String text = BehaviorScenarioRunner.read(root, "journal.jsonl");
            check(text.endsWith("\n"));
            for (String line : text.lines().toList()) session.replay(BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(line)));
            check(session.sequence > 0);
            if (writable) check(!session.stopped && session.reservations.size() == session.receipts.size()
               && !session.slots.containsValue("STARTED"));
         } else {
            // A missing journal alongside previous evidence must not silently create a new budget.
            try (var entries = Files.list(lockPath.getParent())) {
               check(entries.allMatch(path -> path.getFileName().toString().equals("cohort.lock")));
            }
         }
         if (!writable) { check(session.sequence > 0); return session; }
         session.journal = FileChannel.open(journalPath, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
            StandardOpenOption.APPEND, LinkOption.NOFOLLOW_LINKS);
         if (session.sequence == 0) session.append("HEADER", Map.of("identity", identity, "version", "controlled-cohort-v1", "buildDigest", BUILD_DIGEST));
         return session;
      } catch (Exception e) {
         session.close();
         throw new IllegalStateException("cohort locked, interrupted, stopped or inconsistent; no replay permitted");
      }
   }
   synchronized Slot begin(String scenario, String mode) {
      check(!stopped && List.of("baseline", "application").contains(mode)
         && BehaviorScenarioRunner.inventory().stream().anyMatch(r -> scenario.equals(r.get("id"))));
      Slot slot = new Slot(scenario, mode);
      check(!slots.containsKey(slot.key()) && !slots.containsValue("STARTED"));
      append("BEGIN", Map.of("slot", slot.key()));
      return slot;
   }
   synchronized int reserve(Slot slot, String request, String prompt, String messages, boolean image) {
      check(!stopped && "STARTED".equals(slots.get(slot.key())) && reservations.size() < 276);
      check(reservations.values().stream().filter(r -> slot.key().equals(r.get("slot"))).count() < 3);
      check(reservations.size() == receipts.size());
      for (String hash : List.of(request, prompt, messages)) check(hash.matches("[a-f0-9]{64}"));
      int ordinal = reservations.size() + 1;
      append("RESERVE", Map.of("slot", slot.key(), "ordinal", ordinal, "requestDigest", request,
         "systemPromptDigest", prompt, "messagesDigest", messages, "imageDelivered", image));
      return ordinal;
   }
   synchronized void settle(Slot slot, int ordinal, Map<String, Object> receipt) {
      check(reservations.containsKey(ordinal) && !receipts.containsKey(ordinal)
         && slot.key().equals(reservations.get(ordinal).get("slot")));
      String path = "transport/" + ordinal + ".json";
      String text = Json.of(receipt).toStringPretty();
      writeNew(root, path, text);
      append("SETTLE", Map.of("slot", slot.key(), "ordinal", ordinal, "receiptPath", path,
         "receiptDigest", Sha256.a(text), "status", receipt.get("status")));
   }
   synchronized void complete(Slot slot, Map<String, Object> record) {
      check(!stopped && "STARTED".equals(slots.get(slot.key())) && reservations.size() == receipts.size());
      String path = "records/" + slot.key() + ".json";
      String text = Json.of(record).toStringPretty(); writeNew(root, path, text);
      append("COMPLETE", Map.of("slot", slot.key(), "recordPath", path, "recordDigest", Sha256.a(text)));
   }
   synchronized void stop(String reason) { if (!stopped) append("STOP", Map.of("reason", reason)); }
   synchronized int attempts() { return reservations.size(); }
   synchronized boolean blocked() { return stopped || reservations.size() != receipts.size() || slots.containsValue("STARTED"); }
   synchronized boolean hasSlot(String scenario, String mode) { return slots.containsKey(scenario + "/" + mode); }
   synchronized List<Map<String, Object>> records() { return List.copyOf(records); }
   Path root() { return root; }
   Map<String, Object> identity() { return identity; }
   synchronized List<Map<String, Object>> transport(Slot slot) {
      List<Map<String, Object>> result = new ArrayList<>();
      reservations.forEach((ordinal, reservation) -> {
         if (slot.key().equals(reservation.get("slot"))) {
            var combined = new LinkedHashMap<>(reservation);
            if (receipts.containsKey(ordinal)) combined.put("receipt", receipts.get(ordinal));
            result.add(combined);
         }
      });
      return result;
   }
   private void append(String type, Map<String, Object> fields) {
      Map<String, Object> event = new LinkedHashMap<>(fields);
      event.put("type", type); event.put("sequence", sequence + 1); event.put("previous", previous);
      event.put("at", Instant.now().toString()); event.put("hash", Sha256.a(Json.of(event).toString()));
      byte[] bytes = (Json.of(event).toString() + "\n").getBytes(StandardCharsets.UTF_8);
      try {
         check(journal.size() + bytes.length <= 2 * 1024 * 1024);
         ByteBuffer buffer = ByteBuffer.wrap(bytes); while (buffer.hasRemaining()) journal.write(buffer);
         journal.force(true); forceDirectory(root);
         replay(event);
      } catch (Exception e) { stopped = true; throw new IllegalStateException("durable cohort write failed; stop without replay"); }
   }
   private void replay(Map<String, Object> event) {
      var unsigned = new LinkedHashMap<>(event); Object hash = unsigned.remove("hash");
      check(Sha256.a(Json.of(unsigned).toString()).equals(hash) && previous.equals(event.get("previous"))
         && ((Number) event.get("sequence")).intValue() == sequence + 1);
      String type = (String) event.get("type"), key = (String) event.get("slot");
      switch (type) {
         case "HEADER" -> check(sequence == 0 && identity.equals(event.get("identity")) && "controlled-cohort-v1".equals(event.get("version"))
            && BUILD_DIGEST.equals(event.get("buildDigest")));
         case "BEGIN" -> { check(!stopped && !slots.containsKey(key) && !slots.containsValue("STARTED")); slots.put(key, "STARTED"); }
         case "RESERVE" -> {
            int ordinal = ((Number) event.get("ordinal")).intValue();
            check(!stopped && "STARTED".equals(slots.get(key)) && ordinal == reservations.size() + 1 && ordinal <= 276
               && reservations.size() == receipts.size()
               && reservations.values().stream().filter(r -> key.equals(r.get("slot"))).count() < 3);
            reservations.put(ordinal, event);
         }
         case "SETTLE" -> {
            int ordinal = ((Number) event.get("ordinal")).intValue();
            check(reservations.containsKey(ordinal) && !receipts.containsKey(ordinal) && key.equals(reservations.get(ordinal).get("slot")));
            String text = BehaviorScenarioRunner.read(root, (String) event.get("receiptPath"));
            check(Sha256.a(text).equals(event.get("receiptDigest")));
            var receipt = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(text));
            check(receipt.get("status").equals(event.get("status"))); receipts.put(ordinal, receipt);
            if (!"OBSERVED".equals(receipt.get("status"))) stopped = true;
         }
         case "COMPLETE" -> {
            check(!stopped && "STARTED".equals(slots.get(key)) && receipts.size() == reservations.size());
            String text = BehaviorScenarioRunner.read(root, (String) event.get("recordPath"));
            check(Sha256.a(text).equals(event.get("recordDigest")));
            records.add(BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(text))); slots.put(key, "COMPLETE");
         }
         case "STOP" -> stopped = true;
         default -> throw new IllegalStateException("unknown cohort journal event");
      }
      sequence++; previous = (String) hash;
   }
   static void writeNew(Path root, String relative, String text) {
      Path path = BehaviorScenarioRunner.confined(root, relative);
      byte[] bytes = text.getBytes(StandardCharsets.UTF_8); check(bytes.length <= 2 * 1024 * 1024);
      try {
         createDurableDirectories(path.getParent());
         try (var channel = FileChannel.open(path, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
            var buffer = ByteBuffer.wrap(bytes); while (buffer.hasRemaining()) channel.write(buffer); channel.force(true);
         }
         forceDirectory(path.getParent());
      } catch (IOException e) { throw new IllegalStateException("cannot retain immutable cohort evidence"); }
   }
   private static void createDurableDirectories(Path directory) throws IOException {
      List<Path> missing = new ArrayList<>(); Path parent = directory;
      while (parent != null && !Files.exists(parent, LinkOption.NOFOLLOW_LINKS)) { missing.add(parent); parent = parent.getParent(); }
      Files.createDirectories(directory);
      for (Path created : missing) forceDirectory(created);
      if (parent != null && !missing.isEmpty()) forceDirectory(parent);
   }
   private static void forceDirectory(Path directory) throws IOException {
      try (var channel = FileChannel.open(directory, StandardOpenOption.READ)) { channel.force(true); }
   }
   private static void check(boolean ok) { if (!ok) throw new IllegalStateException("invalid durable cohort state"); }
   public void close() {
      try { if (journal != null) journal.close(); } catch (IOException ignored) { }
      try { if (lock != null) lock.release(); } catch (IOException ignored) { }
      try { if (lockChannel != null) lockChannel.close(); } catch (IOException ignored) { }
   }
}
