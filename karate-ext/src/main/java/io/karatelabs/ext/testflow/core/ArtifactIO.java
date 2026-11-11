package io.karatelabs.ext.testflow.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;

/** Bounded reads with explicit ownership roots; aliases are not evidence identities. */
public final class ArtifactIO {
   private ArtifactIO() { }

   public static Path confined(Path root, Path file) {
      Path base = root.toAbsolutePath().normalize();
      Path target = file.isAbsolute() ? file.toAbsolutePath().normalize() : base.resolve(file).normalize();
      if (!target.startsWith(base)) throw new IllegalArgumentException("artifact escapes its designated root");
      for (Path current = target; current != null; current = current.getParent()) {
         if (Files.isSymbolicLink(current)) throw new IllegalArgumentException("symbolic-link artifact alias is not accepted");
      }
      return target;
   }

   public static byte[] read(Path root, Path file, long maximum) {
      try { return readChecked(root, file, maximum); }
      catch (IOException e) { throw new UncheckedIOException("cannot read confined artifact", e); }
   }

   public static byte[] readChecked(Path root, Path file, long maximum) throws IOException {
      Path target = confined(root, file);
      if (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS))
         throw new IllegalArgumentException("artifact must be a regular file");
      if (Files.size(target) > maximum) throw new IllegalArgumentException("artifact exceeds configured byte limit");
      try (var input = Files.newInputStream(target, LinkOption.NOFOLLOW_LINKS)) {
         ByteArrayOutputStream bytes = new ByteArrayOutputStream();
         byte[] buffer = new byte[8192];
         long total = 0;
         int n;
         while ((n = input.read(buffer)) != -1) {
            total += n;
            if (total > maximum) throw new IllegalArgumentException("artifact exceeds configured byte limit");
            bytes.write(buffer, 0, n);
         }
         return bytes.toByteArray();
      }
   }
}
