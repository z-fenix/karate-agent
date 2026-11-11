package io.karatelabs.ext.testflow.intake;

import io.karatelabs.ext.testflow.core.Workspace;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class PencilSnapshotImporterTest {
   @Rule public TemporaryFolder temp = new TemporaryFolder();

   @Test public void explicitSnapshotIsInventoriedWithoutClaimingVisualOrNavigationProof() throws Exception {
      Path root = temp.newFolder().toPath();
      Files.writeString(root.resolve("intent.md"), "# Checkout\n");
      Files.writeString(root.resolve("pencil.json"), snapshot("checkout"));
      Workspace workspace = Workspace.create(root, "pencil");
      IntakeResult result = new SourceIntakeService(workspace).intake(new IntakeRequest(
         List.of(Path.of("intent.md")), List.of(Path.of("pencil.json")), null));
      assertEquals(IntakeResult.Status.READY, result.status());
      Path inventory = workspace.resolve("source/prototype-inventory.json");
      assertTrue("explicit exported snapshot must produce a structural inventory", Files.isRegularFile(inventory));
      String json = Files.readString(inventory);
      assertTrue(json.contains("disabled"));
      assertTrue(json.contains("pay"));
      assertTrue(json.contains("\"navigationProven\" : false") || json.contains("\"navigationProven\": false"));
      assertTrue(result.inspectedEvidenceIds().isEmpty());
   }

   @Test public void brokenRootAndDuplicateNodeBlockIntakeBeforeAnyPublication() throws Exception {
      for (String malformed : List.of(snapshot("absent"), snapshot("checkout").replace(
         "\"id\":\"pay\"", "\"id\":\"checkout\""))) {
         Path root = temp.newFolder().toPath();
         Files.writeString(root.resolve("intent.md"), "# Checkout\n");
         Files.writeString(root.resolve("snapshot.json"), malformed);
         Workspace workspace = Workspace.create(root, "bad");
         IntakeResult result = new SourceIntakeService(workspace).intake(new IntakeRequest(
            List.of(Path.of("intent.md")), List.of(Path.of("snapshot.json")), null));
         assertEquals("malformed structural snapshot is a blocker", IntakeResult.Status.BLOCKED, result.status());
         assertFalse(Files.exists(workspace.resolve("source/source-manifest.json")));
      }
   }

   @Test public void exportedJsonRejectsDuplicateFieldsAndInvalidBoundsInsteadOfInventingFacts() throws Exception {
      Path root = temp.newFolder().toPath();
      Path file = root.resolve("snapshot.json");
      for (String bad : List.of(snapshot("checkout").replace("\"width\":200", "\"width\":-1"),
         snapshot("checkout").replace("\"id\":\"pay\"", "\"id\":\"fake\",\"id\":\"pay\""))) {
         Files.writeString(file,bad);
         assertThrows(IllegalArgumentException.class, () -> new PencilSnapshotImporter(root).importJson(file));
      }
   }

   @Test public void penAndSymlinkAliasesAreRejectedAndLookupRemainsStructuralAndImmutable() throws Exception {
      Path root = temp.newFolder().toPath();
      Path json = root.resolve("snapshot.json"); Files.writeString(json,snapshot("checkout"));
      var importer = new PencilSnapshotImporter(root);
      var inventory = importer.importJson(json);
      assertNotNull(inventory.page("checkout").variant("disabled"));
      assertFalse(inventory.page("checkout").button("pay").navigationProven());
      assertThrows(UnsupportedOperationException.class, () -> inventory.page("checkout").nodes().clear());
      assertThrows(UnsupportedOperationException.class, () -> inventory.page("checkout").button("pay").properties().clear());
      Path pen = root.resolve("raw.pen");Files.writeString(pen,snapshot("checkout"));
      assertThrows(IllegalArgumentException.class, () -> importer.importJson(pen));
      Path alias=root.resolve("alias.json");Files.createSymbolicLink(alias,json);
      assertThrows(IllegalArgumentException.class, () -> importer.importJson(alias));
      Path outside=temp.newFile("outside.json").toPath();Files.writeString(outside,snapshot("checkout"));
      assertThrows(IllegalArgumentException.class, () -> importer.importJson(outside));
   }

   static String snapshot(String root) {
      return """
         {"roots":["%s"],"pages":[{"root":"%s","nodes":[
         {"id":"checkout","parent":null,"type":"frame","name":"Checkout","bounds":{"x":0,"y":0,"width":200,"height":100}},
         {"id":"disabled","parent":"checkout","type":"variant","name":"disabled","metadata":{"state":"disabled"}},
         {"id":"pay","parent":"disabled","type":"button","name":"Pay","text":"Pay","metadata":{"target":"https://untrusted.invalid"}}
         ]}]}
         """.formatted(root, root);
   }
}
