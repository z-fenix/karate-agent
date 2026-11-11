package io.karatelabs.ext.testflow.automation;

import io.karatelabs.ext.testflow.core.Workspace;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Explicit indexed assets. Optional post-T context permits reviewed source publication, not approval. */
public record AssetWorkflowRequest(Workspace workspace, Map<String, String> assets,
                                   AuthoringContext authoringContext) {
   public static final Set<String> KINDS = Set.of("openapi", "asyncapi", "migration", "link", "rule", "twin", "mock", "governance");
   public AssetWorkflowRequest {
      Objects.requireNonNull(workspace, "workspace");
      assets = Map.copyOf(assets);
      if (assets.isEmpty() || assets.size() > 8 || !KINDS.containsAll(assets.keySet()))
         throw new IllegalArgumentException("explicit supported asset workflows are required");
      if (authoringContext != null && (!workspace.root().equals(authoringContext.workspace().root())))
         throw new SecurityException("asset and authoring workspaces differ");
   }
}
