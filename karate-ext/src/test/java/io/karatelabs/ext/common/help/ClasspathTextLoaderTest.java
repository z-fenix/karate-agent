package io.karatelabs.ext.common.help;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.nio.charset.StandardCharsets;
import org.junit.Test;
import static org.junit.Assert.*;

public class ClasspathTextLoaderTest {
   @Test public void oversizedStreamIsRejectedAfterLimitPlusOneBytesWithoutReadingRemainder() {
      int limit = 2 * 1024 * 1024;
      CountingStream input = new CountingStream(limit * 8);
      assertThrows(IllegalArgumentException.class, () -> readBounded(input, limit));
      assertEquals("must stop at first byte over limit", limit + 1, input.read);
      assertFalse("unbounded readAllBytes must never be used", input.unbounded);
   }

   @Test public void repositoryRejectsOversizedJarStreamBeforeUnboundedMaterialization() throws Exception {
      int limit = 2 * 1024 * 1024;
      CountingStream input = new CountingStream(limit * 8);
      String resource = "META-INF/karate/skills/api/skill.md";
      ClassLoader isolated = new ClassLoader(getClass().getClassLoader()) {
         @Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (!name.equals("io.karatelabs.ext.testflow.stage.SkillResourceRepository")
               && !name.startsWith("io.karatelabs.ext.common.help.")) return super.loadClass(name, resolve);
            Class<?> loaded = findLoadedClass(name);
            if (loaded == null) {
               try (InputStream bytes = getParent().getResourceAsStream(name.replace('.', '/') + ".class")) {
                  byte[] definition = bytes.readAllBytes();
                  loaded = defineClass(name, definition, 0, definition.length);
               } catch (java.io.IOException e) { throw new ClassNotFoundException(name, e); }
            }
            if (resolve) resolveClass(loaded);
            return loaded;
         }
         @Override public java.net.URL getResource(String name) {
            if (!name.equals(resource)) return super.getResource(name);
            try { return new java.net.URL("jar:file:/instrumented-package.jar!/" + name); }
            catch (java.net.MalformedURLException e) { throw new AssertionError(e); }
         }
         @Override public InputStream getResourceAsStream(String name) {
            return name.equals(resource) ? input : super.getResourceAsStream(name);
         }
      };
      Object repository = isolated.loadClass("io.karatelabs.ext.testflow.stage.SkillResourceRepository")
         .getConstructor().newInstance();
      InvocationTargetException failure = assertThrows(InvocationTargetException.class,
         () -> repository.getClass().getMethod("loadSkill", String.class).invoke(repository, "api"));
      assertTrue("expected early limit rejection, got " + failure.getCause(),
         failure.getCause() instanceof IllegalArgumentException);
      assertEquals(limit + 1, input.read);
      assertFalse("repository used unbounded JAR stream read", input.unbounded);
   }

   @Test public void boundedReadPreservesUtf8AndSealedHelpAndRejectsInflationOverLimit() {
      String text = "normal UTF-8 帮助";
      byte[] plain = text.getBytes(StandardCharsets.UTF_8);
      assertEquals(text, readBounded(new ByteArrayInputStream(plain), plain.length));
      byte[] sealed = SealedHelpCodec.a(text);
      assertEquals(text, readBounded(new ByteArrayInputStream(sealed), 256));
      byte[] compressedOversize = SealedHelpCodec.a("x".repeat(8192));
      assertTrue(compressedOversize.length < 256);
      assertThrows(IllegalArgumentException.class,
         () -> readBounded(new ByteArrayInputStream(compressedOversize), 256));
      // The existing general-help decoder remains compatible and unbounded by this scoped policy.
      assertEquals("x".repeat(8192), SealedHelpCodec.b(compressedOversize));
      assertNotNull(ClasspathTextLoader.a("META-INF/karate/skills/api/skill.md"));
   }

   private static String readBounded(InputStream input, int limit) {
      try {
         return (String) ClasspathTextLoader.class.getMethod("readBounded", InputStream.class, int.class)
            .invoke(null, input, limit);
      } catch (NoSuchMethodException e) {
         throw new AssertionError("packaged stream loader must enforce limit before materialization", e);
      } catch (InvocationTargetException e) {
         if (e.getCause() instanceof RuntimeException runtime) throw runtime;
         throw new AssertionError(e.getCause());
      } catch (ReflectiveOperationException e) {
         throw new AssertionError(e);
      }
   }

   private static final class CountingStream extends InputStream {
      private final int size;
      private int read;
      private boolean unbounded;
      private CountingStream(int size) { this.size = size; }
      @Override public int read() { return read++ < size ? 'x' : -1; }
      @Override public int read(byte[] bytes, int offset, int length) {
         if (read == size) return -1;
         int count = Math.min(length, size - read);
         java.util.Arrays.fill(bytes, offset, offset + count, (byte) 'x');
         read += count;
         return count;
      }
      @Override public byte[] readAllBytes() {
         unbounded = true;
         throw new AssertionError("unbounded stream materialization");
      }
   }
}
