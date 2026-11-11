package io.karatelabs.ext.testflow.export;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** Fully validated archive bytes, not extracted files. Entry byte arrays never escape by alias. */
public final class ArchiveContents {
   private final Map<String, byte[]> entries;
   ArchiveContents(Map<String, byte[]> entries) {
      var copy = new LinkedHashMap<String, byte[]>();
      entries.forEach((name, bytes) -> copy.put(name, bytes.clone()));
      this.entries = Collections.unmodifiableMap(copy);
   }
   public Map<String, byte[]> entries() {
      var copy = new LinkedHashMap<String, byte[]>();
      entries.forEach((name, bytes) -> copy.put(name, bytes.clone()));
      return Collections.unmodifiableMap(copy);
   }
   public byte[] entry(String name) { byte[] bytes = entries.get(name); return bytes == null ? null : bytes.clone(); }
}
