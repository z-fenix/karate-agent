package io.karatelabs.ext.testflow.intake;

import io.karatelabs.ext.testflow.core.ArtifactLimits;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Deterministic product-document fixtures. Image bytes are generated from headers so tests never
 * depend on binary blobs committed to the repository.
 */
final class IntakeFixtures {

   private IntakeFixtures() {
   }

   /**
    * Creates a Markdown document that references four bad images in a fixed order (remote,
    * missing, GIF, escaping symlink) followed by one valid PNG.
    */
   static IntakeRequest withRemoteMissingGifAndSymlink(Path projectRoot) {
      write(projectRoot, "docs/prototype.md", String.join("\n",
         "# Prototype",
         "",
         "## Home",
         "",
         "![remote](https://example.invalid/images/remote.png)",
         "![missing](images/missing.png)",
         "![gif](images/anim.gif)",
         "![symlink](images/escape.png)",
         "![home](images/home.png)"));
      writeBytes(projectRoot, "docs/images/anim.gif", gif());
      writeBytes(projectRoot, "docs/images/home.png", png(2, 2));
      Path outside = projectRoot.resolveSibling("intake-outside-image.png");
      writeBytes(outside.getParent(), outside.getFileName().toString(), png(1, 1));
      Path symlink = projectRoot.resolve("docs/images/escape.png");
      try {
         Files.createSymbolicLink(symlink, outside);
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
      return IntakeRequest.documents(Path.of("docs/prototype.md"));
   }

   static byte[] png(int width, int height) {
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      out.writeBytes(new byte[] {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A});
      out.writeBytes(new byte[] {0, 0, 0, 0x0D});
      out.writeBytes("IHDR".getBytes(StandardCharsets.US_ASCII));
      byte[] ihdr = new byte[13];
      putInt(ihdr, 0, width);
      putInt(ihdr, 4, height);
      ihdr[8] = 8;
      ihdr[9] = 6;
      out.writeBytes(ihdr);
      out.writeBytes(new byte[] {0, 0, 0, 0});
      return out.toByteArray();
   }

   static byte[] jpeg(int width, int height) {
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      out.write(0xFF);
      out.write(0xD8);
      out.write(0xFF);
      out.write(0xE0);
      out.write(0x00);
      out.write(0x10);
      out.writeBytes("JFIF".getBytes(StandardCharsets.US_ASCII));
      out.write(0x00);
      out.write(0x01);
      out.write(0x01);
      out.write(0x00);
      out.write(0x00);
      out.write(0x01);
      out.write(0x00);
      out.write(0x01);
      out.write(0x00);
      out.write(0x00);
      out.write(0xFF);
      out.write(0xC0);
      out.write(0x00);
      out.write(0x11);
      out.write(0x08);
      out.write((height >> 8) & 0xFF);
      out.write(height & 0xFF);
      out.write((width >> 8) & 0xFF);
      out.write(width & 0xFF);
      out.write(0x03);
      out.write(0x01);
      out.write(0x11);
      out.write(0x00);
      out.write(0x02);
      out.write(0x11);
      out.write(0x01);
      out.write(0x03);
      out.write(0x11);
      out.write(0x01);
      out.write(0xFF);
      out.write(0xD9);
      return out.toByteArray();
   }

   static byte[] gif() {
      return "GIF89a\u0001\u0000\u0001\u0000\u0000\u0000\u0000;".getBytes(StandardCharsets.US_ASCII);
   }

   static ArtifactLimits limits(int maxFiles, long maxImageBytes, long maxImagePixels, int maxAttachments) {
      ArtifactLimits defaults = ArtifactLimits.defaults();
      return new ArtifactLimits(
         maxFiles,
         maxImageBytes,
         maxImagePixels,
         defaults.maxWorkbookBytes(),
         defaults.maxArchiveExpansionRatio(),
         defaults.maxStageOutputBytes(),
         maxAttachments
      );
   }

   static void write(Path root, String relative, String content) {
      writeBytes(root, relative, content.getBytes(StandardCharsets.UTF_8));
   }

   static void writeBytes(Path root, String relative, byte[] bytes) {
      Path target = root.resolve(relative);
      try {
         Files.createDirectories(target.getParent());
         Files.write(target, bytes);
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
   }

   private static void putInt(byte[] target, int offset, int value) {
      target[offset] = (byte) ((value >> 24) & 0xFF);
      target[offset + 1] = (byte) ((value >> 16) & 0xFF);
      target[offset + 2] = (byte) ((value >> 8) & 0xFF);
      target[offset + 3] = (byte) (value & 0xFF);
   }
}
