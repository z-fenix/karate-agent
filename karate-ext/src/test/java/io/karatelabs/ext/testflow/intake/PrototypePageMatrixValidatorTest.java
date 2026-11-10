package io.karatelabs.ext.testflow.intake;

import io.karatelabs.ext.testflow.core.ValidationIssue;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class PrototypePageMatrixValidatorTest {

   private static final String VALID_MATRIX = """
      {
        "schema": "karate-test-flow-page-matrix/v1",
        "pages": [
          {
            "pageId": "PAGE-001",
            "rootId": "ROOT-001",
            "source": "docs/prototype.md",
            "sourceLine": 3,
            "title": "Home",
            "variants": [
              {
                "variantId": "VARIANT-001",
                "state": "default",
                "applicable": true,
                "source": "docs/prototype.md",
                "sourceLine": 3,
                "visual": {
                  "visibleText": ["Home"],
                  "layout": ["header"],
                  "controls": ["Menu"],
                  "visibleStates": ["default"],
                  "evidenceIds": ["EV-INSPECTED-001"]
                },
                "structure": {
                  "navigation": [
                    {
                      "control": "Menu",
                      "action": "click",
                      "target": "https://example.test/home",
                      "proof": "interactive-trace"
                    }
                  ],
                  "interactions": [],
                  "dataRules": []
                },
                "testPointIds": ["TP-001"],
                "caseIds": [],
                "gaps": []
              },
              {
                "variantId": "VARIANT-002",
                "state": "empty",
                "applicable": false,
                "reason": "not shown in the source",
                "source": "docs/prototype.md",
                "sourceLine": 3
              },
              {
                "variantId": "VARIANT-003",
                "state": "loading",
                "applicable": false,
                "reason": "not shown in the source",
                "source": "docs/prototype.md",
                "sourceLine": 3
              },
              {
                "variantId": "VARIANT-004",
                "state": "error",
                "applicable": false,
                "reason": "not shown in the source",
                "source": "docs/prototype.md",
                "sourceLine": 3
              },
              {
                "variantId": "VARIANT-005",
                "state": "disabled",
                "applicable": false,
                "reason": "not shown in the source",
                "source": "docs/prototype.md",
                "sourceLine": 3
              },
              {
                "variantId": "VARIANT-006",
                "state": "permission",
                "applicable": false,
                "reason": "not shown in the source",
                "source": "docs/prototype.md",
                "sourceLine": 3
              }
            ]
          }
        ]
      }
      """;

   private final JsonMapper mapper = JsonMapper.builder().build();
   private final PrototypePageMatrixValidator validator = new PrototypePageMatrixValidator();

   @Test
   public void validMatrixWithSeparatedVisualAndStructuralChecksHasNoIssues() {
      assertEquals(List.of(), validator.validate(validMatrix()));
      assertEquals(List.of(), validator.validate(json("""
         {"schema": "karate-test-flow-page-matrix/v1", "pages": []}
         """)));
   }

   @Test
   public void requiresEveryApplicableVariantStateIncludingDefault() {
      ObjectNode missingStates = validMatrix();
      ArrayNode variants = (ArrayNode) page(missingStates).get("variants");
      while (variants.size() > 1) {
         variants.remove(1);
      }
      assertTrue(codes(missingStates).contains("missing-variant-state"));
      assertEquals(5, validator.validate(missingStates).stream()
         .filter(issue -> issue.code().equals("missing-variant-state")).count());

      ObjectNode defaultOff = validMatrix();
      ObjectNode defaultVariant = variant(defaultOff, 0);
      defaultVariant.put("applicable", false);
      defaultVariant.put("reason", "unsupported on this page");
      assertTrue(codes(defaultOff).contains("default-variant-must-apply"));

      ObjectNode missingReason = validMatrix();
      variant(missingReason, 1).remove("reason");
      assertTrue(codes(missingReason).contains("missing-not-applicable-reason"));

      ObjectNode unknownState = validMatrix();
      variant(unknownState, 2).put("state", "hover");
      assertTrue(codes(unknownState).contains("unknown-variant-state"));
   }

   @Test
   public void separatesVisualFromStructuralEvidence() {
      ObjectNode missingVisual = validMatrix();
      variant(missingVisual, 0).remove("visual");
      assertTrue(codes(missingVisual).contains("missing-visual-section"));

      ObjectNode missingStructure = validMatrix();
      variant(missingStructure, 0).remove("structure");
      assertTrue(codes(missingStructure).contains("missing-structure-section"));

      ObjectNode structuralInVisual = validMatrix();
      ((ObjectNode) variant(structuralInVisual, 0).get("visual")).putArray("navigation");
      assertTrue(codes(structuralInVisual).contains("visual-contains-structural-field"));

      ObjectNode visualInStructure = validMatrix();
      ((ObjectNode) variant(visualInStructure, 0).get("structure")).putArray("controls");
      assertTrue(codes(visualInStructure).contains("structure-contains-visual-field"));
   }

   @Test
   public void staticButtonsCannotProveNavigation() {
      ObjectNode staticImage = validMatrix();
      navigation(staticImage, 0).put("proof", "static-image");
      List<ValidationIssue> issues = validator.validate(staticImage);
      assertTrue(codes(staticImage).contains("static-image-cannot-prove-navigation"));
      assertTrue(issues.stream().anyMatch(issue ->
         issue.path().equals("/pages/0/variants/0/structure/navigation/0/proof")));

      ObjectNode staticButton = validMatrix();
      navigation(staticButton, 0).put("proof", "visible-button");
      assertTrue(codes(staticButton).contains("static-image-cannot-prove-navigation"));

      ObjectNode unknownProof = validMatrix();
      navigation(unknownProof, 0).put("proof", "guess");
      assertTrue(codes(unknownProof).contains("unsupported-navigation-proof"));

      ObjectNode missingTarget = validMatrix();
      navigation(missingTarget, 0).remove("target");
      assertTrue(codes(missingTarget).contains("missing-navigation-target"));

      ObjectNode unknownTarget = validMatrix();
      navigation(unknownTarget, 0).put("target", "PAGE-999");
      assertTrue(codes(unknownTarget).contains("unknown-navigation-target"));
   }

   @Test
   public void rejectsDuplicateAndMissingIdentity() {
      ObjectNode duplicates = validMatrix();
      ObjectNode copy = page(duplicates).deepCopy();
      ((ArrayNode) duplicates.get("pages")).add(copy);
      Set<String> duplicateCodes = codes(duplicates);
      assertTrue(duplicateCodes.contains("duplicate-page-id"));
      assertTrue(duplicateCodes.contains("duplicate-root-id"));
      assertTrue(duplicateCodes.contains("duplicate-variant-id"));

      ObjectNode missingIdentity = validMatrix();
      page(missingIdentity).remove("pageId");
      page(missingIdentity).remove("rootId");
      page(missingIdentity).remove("source");
      page(missingIdentity).remove("variants");
      Set<String> missingCodes = codes(missingIdentity);
      assertTrue(missingCodes.contains("missing-page-id"));
      assertTrue(missingCodes.contains("missing-root-id"));
      assertTrue(missingCodes.contains("missing-page-source"));
      assertTrue(missingCodes.contains("missing-variants"));
   }

   @Test
   public void rejectsMalformedRootAndSchemas() {
      assertTrue(codes(json("[1,2]")).contains("invalid-root"));

      Set<String> missing = codes(json("{}"));
      assertTrue(missing.contains("missing-schema"));
      assertTrue(missing.contains("missing-pages"));

      assertTrue(codes(json("""
         {"schema": "wrong/v1", "pages": []}
         """)).contains("invalid-schema"));

      assertTrue(codes(json("""
         {"schema": "karate-test-flow-page-matrix/v1", "pages": {}}
         """)).contains("invalid-pages-type"));
   }

   @Test
   public void validatesOptionalVisualAndListFieldTypes() {
      ObjectNode badList = validMatrix();
      variant(badList, 0).put("testPointIds", "TP-001");
      assertTrue(codes(badList).contains("invalid-list-field"));

      ObjectNode missingTestPoints = validMatrix();
      variant(missingTestPoints, 0).remove("testPointIds");
      assertTrue(codes(missingTestPoints).contains("missing-test-points"));

      ObjectNode badVisual = validMatrix();
      ((ObjectNode) variant(badVisual, 0).get("visual")).put("visibleText", "Home");
      assertTrue(codes(badVisual).contains("invalid-visual-field-type"));

      ObjectNode badNavigation = validMatrix();
      ((ObjectNode) variant(badNavigation, 0).get("structure")).put("navigation", "Menu");
      assertTrue(codes(badNavigation).contains("invalid-navigation-type"));
   }

   private ObjectNode validMatrix() {
      return (ObjectNode) mapper.readTree(VALID_MATRIX);
   }

   private JsonNode json(String value) {
      return mapper.readTree(value);
   }

   private Set<String> codes(JsonNode matrix) {
      return validator.validate(matrix).stream()
         .map(ValidationIssue::code)
         .collect(Collectors.toSet());
   }

   private ObjectNode page(ObjectNode matrix) {
      return (ObjectNode) matrix.get("pages").get(0);
   }

   private ObjectNode variant(ObjectNode matrix, int index) {
      return (ObjectNode) page(matrix).get("variants").get(index);
   }

   private ObjectNode navigation(ObjectNode matrix, int index) {
      return (ObjectNode) variant(matrix, 0).get("structure").get("navigation").get(index);
   }
}
