package io.karatelabs.ext.testflow.export;

import io.karatelabs.ext.testflow.core.ArtifactLimits;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream;
import org.junit.Test;
import static org.junit.Assert.*;

public class SecureArchiveReaderTest {
   @org.junit.Rule public org.junit.rules.TemporaryFolder temp = new org.junit.rules.TemporaryFolder();

   @Test public void forgedCentralCompressedSizeCannotHidePerEntryExpansion() throws Exception {
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      try (var zip = new java.util.zip.ZipOutputStream(out)) {
         zip.putNextEntry(new java.util.zip.ZipEntry("first.txt"));
         zip.write("x".repeat(4000).getBytes(StandardCharsets.UTF_8)); zip.closeEntry();
         zip.putNextEntry(new java.util.zip.ZipEntry("padding.bin"));
         byte[] padding = new byte[8000]; new java.util.Random(47).nextBytes(padding);
         zip.write(padding); zip.closeEntry();
      }
      byte[] forged = out.toByteArray();
      var limits = new ArtifactLimits(10,100,100,20000,5,20000,5);
      assertThrows(IllegalArgumentException.class, () -> new SecureArchiveReader().readBytes(forged, limits));
      int central = -1;
      for (int i=0;i<forged.length-4;i++) if ((forged[i]&255)==0x50 && forged[i+1]==0x4b && forged[i+2]==1 && forged[i+3]==2) { central=i; break; }
      assertTrue(central > 0);
      java.nio.ByteBuffer.wrap(forged).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(central+20, 1000);
      assertThrows("forged central size cannot authorize a high-ratio first deflate stream", IllegalArgumentException.class,
         () -> new SecureArchiveReader().readBytes(forged, limits));
   }

   @Test public void archiveEndRecordCannotAdvertiseADifferentEntryCount() throws Exception {
      byte[] bytes = zip("content.json",0100644,"{}");
      int end=bytes.length-22;
      bytes[end+8]=0;bytes[end+9]=0;bytes[end+10]=0;bytes[end+11]=0;
      java.nio.file.Path file=temp.newFile("wrong-count.zip").toPath();java.nio.file.Files.write(file,bytes);
      assertThrows(IllegalArgumentException.class, () -> new SecureArchiveReader().read(file,ArtifactLimits.defaults()));
   }

   @Test public void genericXmindHasNoWorkbookRequirementsAndRejectedArchivesNeverExtract() throws Exception {
      java.nio.file.Path directory=temp.newFolder().toPath();
      java.nio.file.Files.writeString(directory.resolve("keep.txt"),"preexisting");
      ByteArrayOutputStream bytes=new ByteArrayOutputStream();
      try(ZipArchiveOutputStream zip=new ZipArchiveOutputStream(bytes)) { put(zip,"content.json",0100644,"[]"); }
      java.nio.file.Path file=directory.resolve("map.xmind");java.nio.file.Files.write(file,bytes.toByteArray());
      ArchiveContents valid=new SecureArchiveReader().read(file,ArtifactLimits.defaults());
      assertEquals("[]",new String(valid.entry("content.json"),StandardCharsets.UTF_8));
      byte[] copy=valid.entry("content.json");copy[0]='X';assertEquals('[',valid.entry("content.json")[0]);
      var tight=new ArtifactLimits(1,100,100,10000,10,10000,1);
      java.nio.file.Files.write(file,zip("content.json",0100644,"{}"));
      assertThrows(IllegalArgumentException.class,()->new SecureArchiveReader().read(file,tight));
      byte[] truncated=java.util.Arrays.copyOf(bytes.toByteArray(),bytes.size()-3);java.nio.file.Files.write(file,truncated);
      assertThrows(IllegalArgumentException.class,()->new SecureArchiveReader().read(file,ArtifactLimits.defaults()));
      for(String name:java.util.List.of("../escape","/absolute","C:/drive","a\\\\b","a/./b","a//b")) {
         java.nio.file.Files.write(file,zip(name,0100644,"payload"));
         assertThrows(name,IllegalArgumentException.class,()->new SecureArchiveReader().read(file,ArtifactLimits.defaults()));
      }
      assertEquals("preexisting",java.nio.file.Files.readString(directory.resolve("keep.txt")));
      try(var files=java.nio.file.Files.list(directory)) { assertEquals(2,files.count()); }
   }

   @Test public void workbookRejectsSymlinkAndDriveAliasBeforeWorkbookParsing() throws Exception {
      assertThrows("symlink is not a workbook part", IllegalArgumentException.class,
         () -> XlsxSupport.validatePackage(zip("xl/link.xml", 0120777, "target"), ArtifactLimits.defaults()));
      assertThrows("drive spelling cannot name an artifact", IllegalArgumentException.class,
         () -> XlsxSupport.validatePackage(zip("C:/payload.xml", 0100644, "payload"), ArtifactLimits.defaults()));
   }
   @Test public void individualEntryExpansionCannotHideBehindOtherCompressedParts() throws Exception {
      ArtifactLimits limits = new ArtifactLimits(10, 100, 100, 10000, 10, 100000, 5);
      assertThrows("entry ratio must be enforced while streaming", IllegalArgumentException.class,
         () -> XlsxSupport.validatePackage(zip("xl/worksheets/sheet1.xml", 0100644, "x".repeat(3000)), limits));
   }
   static byte[] zip(String name, int mode, String content) throws Exception {
      ByteArrayOutputStream bytes = new ByteArrayOutputStream();
      try (ZipArchiveOutputStream zip = new ZipArchiveOutputStream(bytes)) {
         put(zip, "[Content_Types].xml", 0100644, "<Types/>");
         put(zip, "xl/workbook.xml", 0100644, "<workbook/>");
         put(zip, name, mode, content);
      }
      return bytes.toByteArray();
   }
   static void put(ZipArchiveOutputStream zip, String name, int mode, String content) throws Exception {
      ZipArchiveEntry entry = new ZipArchiveEntry(name);
      entry.setUnixMode(mode);
      zip.putArchiveEntry(entry);
      zip.write(content.getBytes(StandardCharsets.UTF_8));
      zip.closeArchiveEntry();
   }
}
