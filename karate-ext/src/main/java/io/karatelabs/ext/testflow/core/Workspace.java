package io.karatelabs.ext.testflow.core;

import io.karatelabs.ext.common.AtomicFileWriter;
import io.karatelabs.ext.common.MaxPaths;
import io.karatelabs.ext.common.Sha256;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * A confined workspace directory for one flow: {@code <project-root>/test-flows/<flowId>/}.
 *
 * <p>All resolved paths are checked for {@code ..} traversal and symbolic-link escapes against
 * the real project root. {@link #writeNew} never overwrites an existing artifact and
 * {@link #replaceAtomic} replaces a file atomically.</p>
 */
public final class Workspace {

   public static final String TEST_FLOWS_DIR = "test-flows";

   private static final Pattern FLOW_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,127}");
   private static final int MAX_DEDUP_ATTEMPTS = 10_000;

   /**
    * Directories created for a new workspace. They mirror the design layout, and creating them
    * up front lets stages write into the standard locations without guessing.
    */
   private static final List<String> DEFAULT_DIRECTORIES = List.of(
      "source",
      "clarification",
      "requirements",
      "approvals",
      "design",
      "automation",
      "runs",
      "failures",
      "analyses",
      "bugs",
      "reports",
      "journal"
   );

   /**
    * The minimal analysis-only layout. Analysis-only flows must not materialize main-flow
    * requirements/approval/design/automation/run/failure/Bug skeletons.
    */
   private static final List<String> ANALYSIS_DIRECTORIES = List.of(
      "source",
      "analyses",
      "reports",
      "journal"
   );

   private final Path projectRoot;
   private final Path root;
   private final String flowId;

   private Workspace(Path projectRoot, Path root, String flowId) {
      this.projectRoot = projectRoot;
      this.root = root;
      this.flowId = flowId;
   }

   /**
    * Creates (or re-opens) the workspace directories for a flow. It does not create flow state;
    * {@link FlowStore#create(TestFlowMode)} owns that.
    */
   public static Workspace create(Path projectRoot, String flowId) {
      return create(projectRoot, flowId, DEFAULT_DIRECTORIES);
   }

   /**
    * Creates (or re-opens) only the isolated analysis-only layout for an auxiliary workflow.
    */
   public static Workspace createAnalysis(Path projectRoot, String flowId) {
      return create(projectRoot, flowId, ANALYSIS_DIRECTORIES);
   }

   private static Workspace create(Path projectRoot, String flowId,
                                   List<String> directories) {
      Path rootReal = realProjectRoot(projectRoot);
      String id = validateFlowId(flowId);
      Path testFlows = rootReal.resolve(TEST_FLOWS_DIR);
      createConfinedDirectory(rootReal, testFlows, "test-flows directory");
      Path flowDir = realPath(testFlows).resolve(id);
      createConfinedDirectory(rootReal, flowDir, "flow workspace");
      Workspace workspace = new Workspace(rootReal, realPath(flowDir), id);
      for (String directory : directories) {
         workspace.createDirectory(directory);
      }
      return workspace;
   }

   public static Workspace open(Path projectRoot, String flowId) {
      Path rootReal = realProjectRoot(projectRoot);
      String id = validateFlowId(flowId);
      Path testFlows = rootReal.resolve(TEST_FLOWS_DIR);
      if (!Files.isDirectory(testFlows)) {
         throw new IllegalStateException("test flow workspace does not exist: " + testFlows.resolve(id));
      }
      Path testFlowsReal = realPath(testFlows);
      if (!testFlowsReal.startsWith(rootReal)) {
         throw new SecurityException("test-flows directory escapes the project root through a symbolic link: "
            + testFlows);
      }
      Path flowDir = testFlowsReal.resolve(id);
      if (!Files.isDirectory(flowDir)) {
         throw new IllegalStateException("test flow workspace does not exist: " + flowDir);
      }
      Path flowReal = realPath(flowDir);
      if (!flowReal.startsWith(rootReal)) {
         throw new SecurityException("flow workspace escapes the project root through a symbolic link: " + flowDir);
      }
      return new Workspace(rootReal, flowReal, id);
   }

   public Path projectRoot() {
      return projectRoot;
   }

   public Path root() {
      return root;
   }

   public String flowId() {
      return flowId;
   }

   /**
    * Resolves a workspace-relative path with traversal and symbolic-link confinement.
    */
   public Path resolve(String relative) {
      Objects.requireNonNull(relative, "relative path");
      return MaxPaths.resolveSandboxed(root, relative);
   }

   /**
    * Writes a new artifact, appending {@code -1}, {@code -2}, ... to the stem when the requested
    * name already exists. Existing content is never overwritten.
    */
   public ArtifactRef writeNew(String relative, byte[] content) {
      Objects.requireNonNull(content, "content");
      Path requested = resolve(relative);
      if (requested.equals(root)) {
         throw new IllegalArgumentException("cannot write an artifact at the workspace root");
      }
      createParentDirectories(requested);
      Path candidate = requested;
      for (int attempt = 1; attempt <= MAX_DEDUP_ATTEMPTS; attempt++) {
         try {
            Files.write(candidate, content, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            return artifact(candidate, content);
         } catch (FileAlreadyExistsException e) {
            candidate = deduplicatedName(requested, attempt);
         } catch (IOException e) {
            throw new UncheckedIOException("failed to write artifact: " + candidate, e);
         }
      }
      throw new IllegalStateException("could not find a free artifact name for " + relative);
   }

   /**
    * Atomically replaces (or creates) a workspace-relative artifact.
    */
   public ArtifactRef replaceAtomic(String relative, byte[] content) {
      Objects.requireNonNull(content, "content");
      Path target = resolve(relative);
      if (target.equals(root)) {
         throw new IllegalArgumentException("cannot write an artifact at the workspace root");
      }
      createParentDirectories(target);
      try {
         AtomicFileWriter.a(target, content);
      } catch (IOException e) {
         throw new UncheckedIOException("failed to replace artifact: " + target, e);
      }
      return artifact(target, content);
   }

   private void createDirectory(String relative) {
      createConfinedDirectory(projectRoot, resolve(relative), "workspace directory " + relative);
   }

   private void createParentDirectories(Path target) {
      Path parent = target.getParent();
      if (parent != null) {
         try {
            Files.createDirectories(parent);
         } catch (IOException e) {
            throw new UncheckedIOException("failed to create parent directory: " + parent, e);
         }
      }
   }

   private ArtifactRef artifact(Path file, byte[] content) {
      String path = root.relativize(file).toString().replace('\\', '/');
      return new ArtifactRef(path, Sha256.a(content), content.length);
   }

   private static Path deduplicatedName(Path requested, int attempt) {
      String fileName = requested.getFileName().toString();
      int dot = fileName.lastIndexOf('.');
      String stem = dot > 0 ? fileName.substring(0, dot) : fileName;
      String extension = dot > 0 ? fileName.substring(dot) : "";
      return requested.resolveSibling(stem + "-" + attempt + extension);
   }

   private static Path realProjectRoot(Path projectRoot) {
      if (projectRoot == null) {
         throw new IllegalArgumentException("projectRoot is required");
      }
      Path absolute = projectRoot.toAbsolutePath().normalize();
      if (!Files.isDirectory(absolute)) {
         throw new IllegalStateException("project root is not a directory: " + absolute);
      }
      return realPath(absolute);
   }

   private static Path realPath(Path path) {
      try {
         return path.toRealPath();
      } catch (IOException e) {
         throw new UncheckedIOException("cannot resolve real path: " + path, e);
      }
   }

   private static void createConfinedDirectory(Path rootReal, Path directory, String label) {
      if (Files.isSymbolicLink(directory)) {
         Path linkReal = realPath(directory);
         if (!linkReal.startsWith(rootReal)) {
            throw new SecurityException(label + " escapes the project root through a symbolic link: " + directory);
         }
      }
      try {
         Files.createDirectories(directory);
      } catch (IOException e) {
         throw new UncheckedIOException("failed to create " + label + ": " + directory, e);
      }
      Path real = realPath(directory);
      if (!real.startsWith(rootReal)) {
         throw new SecurityException(label + " escapes the project root through a symbolic link: " + directory);
      }
   }

   private static String validateFlowId(String flowId) {
      if (flowId == null || !FLOW_ID.matcher(flowId).matches()) {
         throw new IllegalArgumentException("invalid flowId: " + flowId);
      }
      return flowId;
   }
}
