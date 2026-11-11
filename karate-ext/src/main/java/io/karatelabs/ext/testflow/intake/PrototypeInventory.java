package io.karatelabs.ext.testflow.intake;

import java.util.List;
import java.util.Map;

/** Structural facts explicitly supplied by an exported snapshot, never visual or interaction proof. */
public record PrototypeInventory(String source, List<Page> pages) {
   public PrototypeInventory { pages = List.copyOf(pages); }
   public Page page(String id) { return pages.stream().filter(p -> p.root().equals(id)).findFirst().orElse(null); }

   public record Page(String root, List<Node> nodes) {
      public Page { nodes = List.copyOf(nodes); }
      public Node variant(String id) {
         return nodes.stream().filter(n -> n.id().equals(id) && ("variant".equals(n.type())
            || n.properties().get("metadata") instanceof Map<?, ?> m && m.containsKey("state")))
            .findFirst().orElse(null);
      }
      public Node button(String id) {
         return nodes.stream().filter(n -> n.id().equals(id) && "button".equals(n.type())).findFirst().orElse(null);
      }
   }
   public record Node(String id, String parent, String type, Map<String, Object> properties) {
      public Node { properties = freezeMap(properties); }
      public boolean navigationProven() { return false; }
      public Map<String, Object> toMap() {
         var map = new java.util.LinkedHashMap<>(properties);
         map.put("navigationProven", false);
         return java.util.Collections.unmodifiableMap(map);
      }
   }
   public Map<String, Object> toMap() {
      return Map.of("source", source, "structuralOnly", true, "pages", pages.stream().map(p ->
         Map.of("root", p.root(), "nodes", p.nodes().stream().map(Node::toMap).toList())).toList());
   }
   private static Map<String, Object> freezeMap(Map<String, Object> input) {
      var result = new java.util.LinkedHashMap<String, Object>();
      input.forEach((k,v) -> result.put(k, freeze(v)));
      return java.util.Collections.unmodifiableMap(result);
   }
   private static Object freeze(Object value) {
      if (value instanceof Map<?, ?> map) {
         var result = new java.util.LinkedHashMap<String, Object>();
         map.forEach((k,v) -> result.put((String) k, freeze(v)));
         return java.util.Collections.unmodifiableMap(result);
      }
      if (value instanceof List<?> list) return list.stream().map(PrototypeInventory::freeze).toList();
      return value;
   }
}
