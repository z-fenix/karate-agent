package io.karatelabs.ext.testflow.export;

import io.karatelabs.ext.testflow.core.ArtifactIO;
import io.karatelabs.ext.testflow.core.ArtifactLimits;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.*;
import java.util.zip.*;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipFile;
import org.apache.commons.compress.utils.SeekableInMemoryByteChannel;

/** One bounded central/local ZIP policy. Validation never extracts or publishes any entry. */
public final class SecureArchiveReader {
   public ArchiveContents read(Path file, ArtifactLimits limits) {
      Path absolute = file.toAbsolutePath().normalize();
      return readBytes(ArtifactIO.read(absolute.getParent(), absolute, limits.maxWorkbookBytes()), limits);
   }

   ArchiveContents readBytes(byte[] bytes, ArtifactLimits limits) {
      Objects.requireNonNull(limits);
      if (bytes.length == 0 || bytes.length > limits.maxWorkbookBytes()) throw invalid("compressed byte limit");
      checkEnd(bytes, limits);
      Map<String, byte[]> contents = new LinkedHashMap<>();
      List<CentralEntry> entries = new ArrayList<>();
      Set<String> aliases = new HashSet<>();
      long total = 0;
      long totalCeiling = Math.min(limits.maxStageOutputBytes(), (long) bytes.length * limits.maxArchiveExpansionRatio());
      try (ZipFile zip = ZipFile.builder().setSeekableByteChannel(new SeekableInMemoryByteChannel(bytes)).get()) {
         var enumeration = zip.getEntries();
         while (enumeration.hasMoreElements()) {
            ZipArchiveEntry entry = enumeration.nextElement();
            if (entries.size() >= limits.maxFiles()) throw invalid("entry count limit");
            String name = validateEntryName(entry.getName());
            String alias = Normalizer.normalize(name, Normalizer.Form.NFC).toLowerCase(Locale.ROOT);
            if (!aliases.add(alias)) throw invalid("duplicate or colliding entry name");
            int type = entry.getUnixMode() & 0170000;
            if (entry.isUnixSymlink() || (type != 0 && type != 0100000 && type != 0040000)
               || (type == 0040000 && !entry.isDirectory())
               || entry.getGeneralPurposeBit().usesEncryption()
               || (entry.getMethod() != ZipEntry.DEFLATED && entry.getMethod() != ZipEntry.STORED)
               || !zip.canReadEntryData(entry)) throw invalid("special, encrypted or unsupported entry");
            long offset = entry.getLocalHeaderOffset();
            if (offset < 0 || offset + 30 > bytes.length || word(bytes, (int) offset, 4) != 0x04034b50L
               || word(bytes, (int) offset + 6, 2) != entry.getRawFlag()
               || word(bytes, (int) offset + 8, 2) != entry.getMethod()) throw invalid("local/central header mismatch");
            long compressed = entry.getCompressedSize();
            if (compressed < 0 || compressed > bytes.length) throw invalid("invalid entry compressed size");
            long ceiling = Math.min(limits.maxStageOutputBytes(), Math.max(1, compressed) * limits.maxArchiveExpansionRatio());
            if (entry.getSize() < 0 || entry.getSize() > ceiling) throw invalid("entry expansion ratio/byte limit");
            ByteArrayOutputStream content = new ByteArrayOutputStream();
            CRC32 crc = new CRC32();
            long actual = 0;
            try (var raw = zip.getRawInputStream(entry);
                 InputStream stream = entry.getMethod() == ZipEntry.DEFLATED ? new ActualInflaterStream(raw) : raw) {
               byte[] buffer = new byte[8192]; int n;
               while ((n = stream.read(buffer)) != -1) {
                  actual += n; total += n;
                  long consumed = stream instanceof ActualInflaterStream inflater ? inflater.consumed() : actual;
                  if (actual > ceiling || total > totalCeiling
                     || actual > Math.max(1, consumed) * limits.maxArchiveExpansionRatio()) throw invalid("streaming expansion ratio/byte limit");
                  crc.update(buffer, 0, n); content.write(buffer, 0, n);
               }
               long consumed = stream instanceof ActualInflaterStream inflater ? inflater.consumed() : actual;
               if (consumed != compressed) throw invalid("local/central compressed size mismatch");
            }
            if (actual != entry.getSize() || crc.getValue() != entry.getCrc()) throw invalid("size/CRC mismatch");
            if (entry.isDirectory() && actual != 0) throw invalid("nonempty directory entry");
            entries.add(new CentralEntry(name, actual, crc.getValue(), compressed));
            contents.put(name, content.toByteArray());
         }
         if (entries.isEmpty()) throw invalid("no entries");
         for (String name : aliases) {
            for (int index = name.indexOf('/'); index >= 0; index = name.indexOf('/', index + 1))
               if (aliases.contains(name.substring(0, index))) throw invalid("file/directory collision");
         }
         crossCheckLocalHeaders(bytes, entries, totalCeiling);
         return new ArchiveContents(contents);
      } catch (IOException e) { throw new IllegalArgumentException("invalid archive ZIP", e); }
   }

   private static void crossCheckLocalHeaders(byte[] bytes, List<CentralEntry> entries, long ceiling) throws IOException {
      int index = 0; long total = 0;
      try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(bytes), StandardCharsets.UTF_8)) {
         ZipEntry local;
         while ((local = zip.getNextEntry()) != null) {
            if (index >= entries.size()) throw invalid("local entry count mismatch");
            CentralEntry expected = entries.get(index++);
            if (!expected.name().equals(local.getName())) throw invalid("local header/central name mismatch");
            long size = 0; CRC32 crc = new CRC32(); byte[] buffer = new byte[8192]; int n;
            while ((n = zip.read(buffer)) != -1) {
               size += n; total += n;
               if (size > expected.size() || total > ceiling) throw invalid("local streaming expansion limit");
               crc.update(buffer, 0, n);
            }
            if (size != expected.size() || crc.getValue() != expected.crc()) throw invalid("local size/CRC mismatch");
            if (local.getCompressedSize() != expected.compressed()) throw invalid("local/central compressed size mismatch");
            zip.closeEntry();
         }
      }
      if (index != entries.size()) throw invalid("central entries have no matching local headers");
   }
   private static String validateEntryName(String name) {
      if (name == null || name.isBlank() || name.startsWith("/") || name.contains("\\")
         || name.contains(":") || name.chars().anyMatch(Character::isISOControl)) throw invalid("unsafe entry name");
      String plain = name.endsWith("/") ? name.substring(0, name.length()-1) : name;
      for (String segment : plain.split("/", -1))
         if (segment.isEmpty() || segment.equals(".") || segment.equals("..")
            || segment.endsWith(".") || segment.endsWith(" ")) throw invalid("unsafe normalized entry name segment");
      return name;
   }
   private static void checkEnd(byte[] bytes, ArtifactLimits limits) {
      int end = -1;
      for (int index = bytes.length - 22; index >= Math.max(0, bytes.length - 65557); index--) {
         if (word(bytes,index,4) == 0x06054b50L && index + 22 + word(bytes,index+20,2) == bytes.length) { end = index; break; }
      }
      if (end < 0 || word(bytes,end+4,2) != 0 || word(bytes,end+6,2) != 0
         || word(bytes,end+8,2) != word(bytes,end+10,2)
         || word(bytes,end+12,4) + word(bytes,end+16,4) != end) throw invalid("truncated, split or unsupported ZIP directory");
      // Count central records before ZipFile materializes its entry index. Never trust EOCD count alone.
      long position = word(bytes,end+16,4); int count = 0;
      while (position < end) {
         if (++count > limits.maxFiles() || position + 46 > end || word(bytes,(int)position,4) != 0x02014b50L)
            throw invalid("central entry count/structure limit");
         int offset = (int) position;
         if (word(bytes,offset+34,2) != 0) throw invalid("split ZIP entry");
         position += 46 + word(bytes,offset+28,2) + word(bytes,offset+30,2) + word(bytes,offset+32,2);
      }
      if (position != end || count != word(bytes,end+10,2)) throw invalid("central entry count mismatch");
   }
   private static long word(byte[] bytes, int offset, int count) {
      long value = 0; for (int i=0;i<count;i++) value |= (long)(bytes[offset+i]&255) << (8*i); return value;
   }
   private static IllegalArgumentException invalid(String reason) { return new IllegalArgumentException("archive rejected: " + reason); }
   private record CentralEntry(String name, long size, long crc, long compressed) { }
   /** Inflater consumption excludes read-ahead and trailing bytes in a forged advertised extent. */
   private static final class ActualInflaterStream extends InflaterInputStream {
      ActualInflaterStream(InputStream raw) { super(raw, new Inflater(true)); }
      long consumed() { return inf.getBytesRead(); }
      @Override public void close() throws IOException {
         try { super.close(); } finally { inf.end(); }
      }
   }
}
