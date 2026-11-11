package io.karatelabs.ext.testflow.intake;

import io.karatelabs.ext.testflow.core.ArtifactIO;
import io.karatelabs.ext.testflow.core.ArtifactLimits;
import java.nio.file.Path;
import java.util.*;

/** Imports only the normalized exported JSON handoff. Contents are never dereferenced. */
public final class PencilSnapshotImporter {
   private final Path root;
   private final ArtifactLimits limits;
   public PencilSnapshotImporter(Path root) { this(root, ArtifactLimits.defaults()); }
   public PencilSnapshotImporter(Path root, ArtifactLimits limits) {
      this.root = Objects.requireNonNull(root).toAbsolutePath().normalize();
      this.limits = Objects.requireNonNull(limits);
   }
   public PrototypeInventory importJson(Path file) {
      if (!file.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".json"))
         throw new IllegalArgumentException("only exported Pencil .json snapshots are supported; .pen is not parsed");
      byte[] bytes = ArtifactIO.read(root, file, limits.maxStageOutputBytes());
      Object parsed = io.karatelabs.ext.testflow.core.InputBudget.parseJson(bytes, limits);
      Map<String, Object> snapshot = object(parsed);
      List<?> roots = array(snapshot.get("roots"));
      List<?> rawPages = array(snapshot.get("pages"));
      if (roots.isEmpty() || roots.size() > limits.maxFiles() || roots.size() != rawPages.size()) throw invalid();
      Set<String> rootIds = new HashSet<>();
      for (Object id : roots) if (!rootIds.add(id(id))) throw invalid();
      Set<String> allIds = new HashSet<>(), pageRoots = new HashSet<>();
      List<PrototypeInventory.Page> pages = new ArrayList<>();
      for (Object rawPage : rawPages) {
         Map<String, Object> page = object(rawPage);
         String pageRoot = id(page.get("root"));
         if (!rootIds.contains(pageRoot) || !pageRoots.add(pageRoot)) throw invalid();
         List<PrototypeInventory.Node> nodes = new ArrayList<>();
         Map<String, PrototypeInventory.Node> byId = new HashMap<>();
         for (Object raw : array(page.get("nodes"))) {
            Map<String, Object> node = object(raw);
            String nodeId = id(node.get("id"));
            if (!allIds.add(nodeId) || allIds.size() > limits.maxFiles()) throw invalid();
            String parent = node.get("parent") == null ? null : id(node.get("parent"));
            String type = id(node.get("type"));
            for (String key : List.of("name", "text"))
               if (node.containsKey(key) && !(node.get(key) instanceof String)) throw invalid();
            for (String key : List.of("bounds", "style", "metadata"))
               if (node.containsKey(key) && !(node.get(key) instanceof Map<?, ?>)) throw invalid();
            if (node.get("bounds") instanceof Map<?, ?> bounds) {
               for (var item : bounds.entrySet()) {
                  if (!(item.getValue() instanceof Number number) || !Double.isFinite(number.doubleValue())
                     || (("width".equals(item.getKey()) || "height".equals(item.getKey())) && number.doubleValue() < 0)) throw invalid();
               }
            }
            PrototypeInventory.Node value = new PrototypeInventory.Node(nodeId, parent, type, node);
            nodes.add(value); byId.put(nodeId, value);
         }
         PrototypeInventory.Node pageNode = byId.get(pageRoot);
         if (pageNode == null || pageNode.parent() != null) throw invalid();
         for (PrototypeInventory.Node value : nodes) {
            Set<String> ancestors = new HashSet<>();
            PrototypeInventory.Node current = value;
            while (!current.id().equals(pageRoot)) {
               if (!ancestors.add(current.id()) || ancestors.size() > 64) throw invalid();
               current = byId.get(current.parent());
               if (current == null) throw invalid();
            }
         }
         pages.add(new PrototypeInventory.Page(pageRoot, nodes));
      }
      return new PrototypeInventory(root.relativize(ArtifactIO.confined(root, file)).toString().replace('\\','/'), pages);
   }
   private static String id(Object value) {
      if (!(value instanceof String text) || text.isBlank() || text.length() > 256) throw invalid();
      return text;
   }
   @SuppressWarnings("unchecked") private static Map<String, Object> object(Object value) {
      if (!(value instanceof Map<?, ?>)) throw invalid();
      return (Map<String, Object>) value;
   }
   private static List<?> array(Object value) { if (!(value instanceof List<?> list)) throw invalid(); return list; }
   private static IllegalArgumentException invalid() {
      return new IllegalArgumentException("Pencil snapshot has malformed, duplicate, unlinked or excessive structural data");
   }
}
