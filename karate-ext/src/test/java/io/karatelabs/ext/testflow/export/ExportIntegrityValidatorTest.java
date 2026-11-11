package io.karatelabs.ext.testflow.export;

import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.core.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class ExportIntegrityValidatorTest {
   @Rule public TemporaryFolder temp = new TemporaryFolder();
   private final ArtifactLimits limits = ArtifactLimits.defaults();

   @Test public void rejectedArchivePathsAreNeverOpenedOutsideTheirOwner() throws Exception {
      Path parent = temp.newFolder().toPath(), root = Files.createDirectory(parent.resolve("owned"));
      byte[] bytes = SecureArchiveReaderTest.zip("content.json",0100644,"{}");
      Path outside = parent.resolve("outside.zip"); Files.write(outside,bytes);
      var ancient = java.nio.file.attribute.FileTime.fromMillis(1000);
      var attributes = Files.getFileAttributeView(outside, java.nio.file.attribute.BasicFileAttributeView.class);
      attributes.setTimes(null,ancient,null);
      new SecureArchiveReader().read(outside,limits);
      assertNotEquals("positive read control must update access time on this filesystem", ancient,
         Files.readAttributes(outside,java.nio.file.attribute.BasicFileAttributes.class).lastAccessTime());
      Files.createSymbolicLink(root.resolve("alias.zip"),outside);
      for (String path : List.of("../outside.zip",outside.toString(),"alias.zip")) {
         attributes.setTimes(null,ancient,null);
         ArtifactRef artifact = new ArtifactRef(path,Sha256.a(bytes),bytes.length);
         var invalid = manifest(root,root,root,List.of(),List.of(artifact),List.of(),List.of());
         assertTrue(codes(invalid).contains("export.artifact.path"));
         assertEquals("path rejection must precede any archive read",ancient,
            Files.readAttributes(outside,java.nio.file.attribute.BasicFileAttributes.class).lastAccessTime());
      }
   }

   @Test public void sourceMutationBetweenRenderAndCommitDoesNotTouchPreviousExports() throws Exception {
      Path project = temp.newFolder().toPath();
      Files.writeString(project.resolve("source.md"), "approved original");
      var source = ExportPublisher.snapshot(project, "source.md", limits);
      Path output = Files.createDirectory(project.resolve("reports"));
      Files.writeString(output.resolve("summary.json"), "previous summary");
      Map<String,byte[]> rendered = Map.of("summary.json", "new summary".getBytes(StandardCharsets.UTF_8));
      Files.writeString(project.resolve("source.md"), "changed after rendering");
      assertThrows(IllegalStateException.class, () -> ExportPublisher.publish(output, rendered,
         List.of(source), List.of(), project, output, List.of("summary.json"), limits));
      assertEquals("previous summary", Files.readString(output.resolve("summary.json")));
      assertEquals("changed after rendering", Files.readString(project.resolve("source.md")));
      try (var paths = Files.list(output)) { assertEquals(1, paths.count()); }
   }

   @Test public void relativeEvidenceMayLeaveReportDirectoryButNotItsDesignatedProject() throws Exception {
      Path project = temp.newFolder().toPath();
      Path output = Files.createDirectory(project.resolve("reports"));
      Files.writeString(project.resolve("evidence.txt"), "actual evidence");
      ArtifactRef link = ref("../evidence.txt", "actual evidence");
      ExportManifest manifest = manifest(output, project, output, List.of(), List.of(), List.of(link), List.of());
      assertTrue(new EvidenceLinkValidator().validate(link, manifest).isEmpty());
      for (ArtifactRef bad : List.of(ref("../../outside.txt", "actual evidence"), ref("https://example.invalid/x", "actual evidence"),
         ref("../evidence.txt", "tampered"), new ArtifactRef("../evidence.txt", link.sha256(), 1)))
         assertFalse(new EvidenceLinkValidator().validate(bad, manifest).isEmpty());
      Files.createSymbolicLink(project.resolve("alias.txt"), project.resolve("evidence.txt"));
      assertFalse(new EvidenceLinkValidator().validate(ref("../alias.txt", "actual evidence"), manifest).isEmpty());
   }

   @Test public void actualSourceDigestSizeAndRequiredAttachmentAreAllNecessary() throws Exception {
      Path project = temp.newFolder().toPath();
      Files.writeString(project.resolve("source.md"), "unchanged");
      var source = ExportPublisher.snapshot(project, "source.md", limits);
      ExportManifest missing = manifest(project, project, project, List.of(source), List.of(), List.of(), List.of("attachment.md"));
      assertTrue(codes(missing).contains("export.attachment.missing"));
      Files.writeString(project.resolve("attachment.md"), "attachment");
      ArtifactRef attachment = ref("attachment.md", "attachment");
      var valid = manifest(project,project,project,List.of(source),List.of(attachment),List.of(),List.of("attachment.md"));
      assertTrue(codes(valid).isEmpty());
      Files.writeString(project.resolve("source.md"), "mutation!");
      assertTrue(codes(valid).contains("export.source.digest"));
   }

   @Test public void archiveAttachmentMustHaveExactOriginalBytesNotJustAListedName() throws Exception {
      Path project = temp.newFolder().toPath();
      Files.writeString(project.resolve("source.md"), "original");
      var source = ExportPublisher.snapshot(project, "source.md", limits);
      byte[] archive = SecureArchiveReaderTest.zip("attachments/source.md", 0100644, "forged");
      Files.write(project.resolve("map.xmind"), archive);
      var manifest = new ExportManifest(project,project,project,List.of(source),
         List.of(new ArtifactRef("map.xmind",Sha256.a(archive),archive.length)),List.of(),List.of("map.xmind"),limits,
         List.of(new ExportManifest.ArchiveAttachment("map.xmind","attachments/source.md",source)));
      assertTrue(codes(manifest).contains("export.attachment.bytes"));
   }

   @Test public void failedOwnerPointerCommitRollsBackTheAlreadyPublishedSet() throws Exception {
      Path root = temp.newFolder().toPath();
      Files.writeString(root.resolve("report.md"), "previous");
      Files.createDirectory(root.resolve("success.json"));
      Map<String,byte[]> planned = new LinkedHashMap<>();
      planned.put("report.md", "rendered".getBytes(StandardCharsets.UTF_8));
      planned.put("report.json", "{}".getBytes(StandardCharsets.UTF_8));
      assertThrows(java.io.UncheckedIOException.class, () -> ExportPublisher.publish(root, planned,
         List.of(),List.of(),root,root,List.copyOf(planned.keySet()),limits, () -> {
            assertEquals("rendered", uncheckedRead(root.resolve("report.md")));
            try { io.karatelabs.ext.common.AtomicFileWriter.a(root.resolve("success.json"), new byte[]{1}); }
            catch (java.io.IOException failure) { throw new java.io.UncheckedIOException(failure); }
         }));
      assertEquals("previous", Files.readString(root.resolve("report.md")));
      assertFalse(Files.exists(root.resolve("report.json")));
      assertTrue(Files.isDirectory(root.resolve("success.json")));
   }

   private static String uncheckedRead(Path path) {
      try { return Files.readString(path); }
      catch (java.io.IOException failure) { throw new java.io.UncheckedIOException(failure); }
   }

   @Test public void countAndDeclaredByteLimitsRejectBeforeOpeningAnyArtifact() throws Exception {
      Path root = temp.newFolder().toPath();
      var small = new ArtifactLimits(1,100,100,1000,10,128,1);
      var oversized = new ArtifactRef("missing.md", "a".repeat(64), Long.MAX_VALUE);
      var manifest = new ExportManifest(root,root,root,List.of(),List.of(oversized),List.of(),List.of(),small);
      assertEquals(List.of("export.bytes.limit"), codes(manifest));
      var tooMany = new ExportManifest(root,root,root,List.of(),List.of(oversized,oversized),List.of(),List.of(),small);
      assertEquals(List.of("export.count.limit"), codes(tooMany));
   }

   @Test public void sourceReceiptsCannotUseNoncanonicalPathAliases() throws Exception {
      Path project = temp.newFolder().toPath();
      Files.writeString(project.resolve("source.md"), "source");
      var alias = new ExportManifest.SourceSnapshot(project, ref("unused/../source.md", "source"));
      assertTrue(codes(manifest(project, project, project, List.of(alias), List.of(), List.of(), List.of()))
         .contains("export.source.path"));
   }

   @Test public void laterPublicationFailureRestoresOnlyOwnedFilesAndPreservesInputs() throws Exception {
      Path project = temp.newFolder().toPath();
      Files.writeString(project.resolve("source.md"), "original");
      var source = ExportPublisher.snapshot(project, "source.md", limits);
      Path reports = Files.createDirectory(project.resolve("reports"));
      Files.writeString(reports.resolve("first.md"), "previous");
      Files.createDirectory(reports.resolve("last.json"));
      Map<String,byte[]> rendered = new LinkedHashMap<>();
      rendered.put("first.md", "first rendered".getBytes(StandardCharsets.UTF_8));
      rendered.put("new.md", "new rendered".getBytes(StandardCharsets.UTF_8));
      rendered.put("last.json", "last rendered".getBytes(StandardCharsets.UTF_8));
      assertThrows(IllegalArgumentException.class, () -> ExportPublisher.publish(reports, rendered,
         List.of(source),List.of(),project,reports,List.copyOf(rendered.keySet()),limits));
      assertEquals("previous",Files.readString(reports.resolve("first.md")));
      assertFalse(Files.exists(reports.resolve("new.md")));
      assertTrue(Files.isDirectory(reports.resolve("last.json")));
      assertEquals("original",Files.readString(project.resolve("source.md")));
   }
   private ArtifactRef ref(String path,String text) { byte[] bytes=text.getBytes(StandardCharsets.UTF_8);return new ArtifactRef(path,Sha256.a(bytes),bytes.length); }
   private List<String> codes(ExportManifest manifest) {return new ExportIntegrityValidator().validate(manifest).stream().map(ValidationIssue::code).toList();}
   private ExportManifest manifest(Path artifacts,Path evidence,Path links,List<ExportManifest.SourceSnapshot> sources,List<ArtifactRef> refs,List<ArtifactRef> evidenceRefs,List<String> required) {
      return new ExportManifest(artifacts,evidence,links,sources,refs,evidenceRefs,required,limits);
   }
}
