package io.karatelabs.ext.testflow.intake;

import io.karatelabs.ext.testflow.core.ValidationIssue;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;

/**
 * Deterministic structural validation for {@code prototype-page-matrix.json}.
 *
 * <p>Visual appearance and structural/interaction evidence are validated separately. Every page
 * must declare whether each applicable UI state (default, empty, loading, error, disabled,
 * permission) applies, and a static image or visible button can never prove navigation.</p>
 */
public final class PrototypePageMatrixValidator {

   public static final String SCHEMA = "karate-test-flow-page-matrix/v1";

   private static final List<String> VARIANT_STATES = List.of(
      "default", "empty", "loading", "error", "disabled", "permission");
   private static final Set<String> VISUAL_FIELDS = Set.of(
      "visibleText", "layout", "controls", "visibleStates", "evidenceIds");
   private static final Set<String> STRUCTURE_FIELDS = Set.of(
      "navigation", "interactions", "dataRules");
   private static final Set<String> VALID_NAVIGATION_PROOFS = Set.of(
      "interactive-trace", "recorded-session", "explicit-documentation", "explicit-requirement");
   private static final Set<String> STATIC_NAVIGATION_PROOFS = Set.of(
      "static-image", "static-button", "visible-control", "visible-button", "screenshot");
   private static final Pattern PAGE_ID = Pattern.compile("^PAGE-[A-Za-z0-9._-]+$");

   public List<ValidationIssue> validate(JsonNode matrix) {
      List<ValidationIssue> issues = new ArrayList<>();
      if (matrix == null || !matrix.isObject()) {
         issues.add(ValidationIssue.of("invalid-root", "page matrix must be a JSON object"));
         return issues;
      }
      JsonNode schema = matrix.get("schema");
      if (schema == null) {
         issues.add(ValidationIssue.at("missing-schema", "/schema", "page matrix schema is required"));
      } else if (!schema.isTextual() || !SCHEMA.equals(schema.asText())) {
         issues.add(ValidationIssue.at("invalid-schema", "/schema",
            "page matrix schema must be " + SCHEMA));
      }
      JsonNode pages = matrix.get("pages");
      if (pages == null) {
         issues.add(ValidationIssue.at("missing-pages", "/pages", "pages array is required"));
         return issues;
      }
      if (!pages.isArray()) {
         issues.add(ValidationIssue.at("invalid-pages-type", "/pages", "pages must be an array"));
         return issues;
      }

      Set<String> pageIds = new HashSet<>();
      Set<String> rootIds = new HashSet<>();
      Set<String> variantIds = new HashSet<>();
      List<PageContext> contexts = new ArrayList<>();

      for (int pageIndex = 0; pageIndex < pages.size(); pageIndex++) {
         JsonNode page = pages.get(pageIndex);
         String pagePath = "/pages/" + pageIndex;
         if (page == null || !page.isObject()) {
            issues.add(ValidationIssue.at("invalid-page", pagePath, "page must be an object"));
            continue;
         }
         String pageId = text(page, "pageId");
         if (blank(pageId)) {
            issues.add(ValidationIssue.at("missing-page-id", pagePath + "/pageId",
               "pageId is required"));
         } else if (!pageIds.add(pageId)) {
            issues.add(ValidationIssue.at("duplicate-page-id", pagePath + "/pageId",
               "duplicate pageId: " + pageId));
         }
         String rootId = text(page, "rootId");
         if (blank(rootId)) {
            issues.add(ValidationIssue.at("missing-root-id", pagePath + "/rootId",
               "rootId is required"));
         } else if (!rootIds.add(rootId)) {
            issues.add(ValidationIssue.at("duplicate-root-id", pagePath + "/rootId",
               "duplicate rootId: " + rootId));
         }
         if (blank(text(page, "source"))) {
            issues.add(ValidationIssue.at("missing-page-source", pagePath + "/source",
               "every page must cite its source document"));
         }

         JsonNode variants = page.get("variants");
         if (variants == null) {
            issues.add(ValidationIssue.at("missing-variants", pagePath + "/variants",
               "variants array is required"));
            contexts.add(new PageContext(pageIndex, List.of(), Set.of(), false));
            continue;
         }
         if (!variants.isArray()) {
            issues.add(ValidationIssue.at("invalid-variants-type", pagePath + "/variants",
               "variants must be an array"));
            contexts.add(new PageContext(pageIndex, List.of(), Set.of(), false));
            continue;
         }

         Set<String> states = new LinkedHashSet<>();
         List<VariantContext> applicable = new ArrayList<>();
         for (int variantIndex = 0; variantIndex < variants.size(); variantIndex++) {
            JsonNode variant = variants.get(variantIndex);
            String variantPath = pagePath + "/variants/" + variantIndex;
            if (variant == null || !variant.isObject()) {
               issues.add(ValidationIssue.at("invalid-variant", variantPath,
                  "variant must be an object"));
               continue;
            }
            String variantId = text(variant, "variantId");
            if (blank(variantId)) {
               issues.add(ValidationIssue.at("missing-variant-id", variantPath + "/variantId",
                  "variantId is required"));
            } else if (!variantIds.add(variantId)) {
               issues.add(ValidationIssue.at("duplicate-variant-id", variantPath + "/variantId",
                  "duplicate variantId: " + variantId));
            }
            String state = text(variant, "state");
            if (blank(state)) {
               issues.add(ValidationIssue.at("missing-variant-state", variantPath + "/state",
                  "variant state is required"));
            } else if (!VARIANT_STATES.contains(state)) {
               issues.add(ValidationIssue.at("unknown-variant-state", variantPath + "/state",
                  "unknown variant state: " + state));
            } else if (!states.add(state)) {
               issues.add(ValidationIssue.at("duplicate-variant-state", variantPath + "/state",
                  "duplicate variant state: " + state));
            }

            JsonNode applicableNode = variant.get("applicable");
            boolean applicability = applicableNode != null
               && applicableNode.isBoolean()
               && applicableNode.asBoolean();
            if (applicableNode == null || !applicableNode.isBoolean()) {
               issues.add(ValidationIssue.at("invalid-applicability", variantPath + "/applicable",
                  "applicable must be a boolean"));
            } else if (!applicability) {
               if ("default".equals(state)) {
                  issues.add(ValidationIssue.at("default-variant-must-apply", variantPath,
                     "the default variant must be applicable"));
               }
               if (blank(text(variant, "reason"))) {
                  issues.add(ValidationIssue.at("missing-not-applicable-reason", variantPath,
                     "a non-applicable variant must record why it does not apply"));
               }
            }
            if (applicability) {
               applicable.add(new VariantContext(variant, variantPath));
            }
         }
         contexts.add(new PageContext(pageIndex, applicable, states, true));
      }

      for (PageContext context : contexts) {
         if (!context.checkCoverage()) {
            continue;
         }
         for (String state : VARIANT_STATES) {
            if (!context.states().contains(state)) {
               issues.add(ValidationIssue.at("missing-variant-state",
                  "/pages/" + context.index() + "/variants",
                  "page does not identify the " + state + " variant"));
            }
         }
      }
      for (PageContext context : contexts) {
         for (VariantContext variant : context.applicable()) {
            validateApplicableVariant(variant, pageIds, issues);
         }
      }
      return issues;
   }

   private void validateApplicableVariant(VariantContext variant, Set<String> pageIds,
                                          List<ValidationIssue> issues) {
      JsonNode node = variant.node();
      String path = variant.path();
      JsonNode visual = node.get("visual");
      JsonNode structure = node.get("structure");
      boolean visualObject = visual != null && visual.isObject();
      boolean structureObject = structure != null && structure.isObject();
      if (!visualObject) {
         issues.add(ValidationIssue.at("missing-visual-section", path + "/visual",
            "an applicable variant requires a visual section"));
      }
      if (!structureObject) {
         issues.add(ValidationIssue.at("missing-structure-section", path + "/structure",
            "an applicable variant requires a structure section"));
      }
      if (visualObject) {
         for (String field : STRUCTURE_FIELDS) {
            if (visual.has(field)) {
               issues.add(ValidationIssue.at("visual-contains-structural-field",
                  path + "/visual/" + field,
                  "structural field '" + field + "' must not be recorded as visual evidence"));
            }
         }
         for (String field : VISUAL_FIELDS) {
            JsonNode value = visual.get(field);
            if (value != null && !value.isArray()) {
               issues.add(ValidationIssue.at("invalid-visual-field-type",
                  path + "/visual/" + field, "visual field '" + field + "' must be an array"));
            }
         }
      }
      if (structureObject) {
         for (String field : VISUAL_FIELDS) {
            if (structure.has(field)) {
               issues.add(ValidationIssue.at("structure-contains-visual-field",
                  path + "/structure/" + field,
                  "visual field '" + field + "' must not be recorded as structural evidence"));
            }
         }
         for (String field : STRUCTURE_FIELDS) {
            JsonNode value = structure.get(field);
            if (value == null) {
               continue;
            }
            if ("navigation".equals(field)) {
               if (!value.isArray()) {
                  issues.add(ValidationIssue.at("invalid-navigation-type",
                     path + "/structure/navigation", "navigation must be an array"));
               } else {
                  validateNavigation(value, pageIds, path + "/structure/navigation", issues);
               }
            } else if (!value.isArray()) {
               issues.add(ValidationIssue.at("invalid-structure-field-type",
                  path + "/structure/" + field, "structural field '" + field + "' must be an array"));
            }
         }
      }
      JsonNode testPointIds = node.get("testPointIds");
      if (testPointIds == null) {
         issues.add(ValidationIssue.at("missing-test-points", path + "/testPointIds",
            "an applicable variant must carry physical test-point IDs"));
      } else if (!testPointIds.isArray()) {
         issues.add(ValidationIssue.at("invalid-list-field", path + "/testPointIds",
            "testPointIds must be an array"));
      } else if (testPointIds.isEmpty()) {
         issues.add(ValidationIssue.at("missing-test-points", path + "/testPointIds",
            "an applicable variant must carry at least one test-point ID"));
      }
      for (String field : List.of("caseIds", "gaps")) {
         JsonNode value = node.get(field);
         if (value != null && !value.isArray()) {
            issues.add(ValidationIssue.at("invalid-list-field", path + "/" + field,
               field + " must be an array"));
         }
      }
   }

   private void validateNavigation(JsonNode navigation, Set<String> pageIds, String path,
                                   List<ValidationIssue> issues) {
      for (int index = 0; index < navigation.size(); index++) {
         JsonNode entry = navigation.get(index);
         String entryPath = path + "/" + index;
         if (entry == null || !entry.isObject()) {
            issues.add(ValidationIssue.at("invalid-navigation-entry", entryPath,
               "navigation entry must be an object"));
            continue;
         }
         if (blank(text(entry, "control"))) {
            issues.add(ValidationIssue.at("missing-navigation-control", entryPath + "/control",
               "navigation entry must name its control"));
         }
         String target = text(entry, "target");
         if (blank(target)) {
            issues.add(ValidationIssue.at("missing-navigation-target", entryPath + "/target",
               "navigation entry must name its target"));
         }
         String proof = text(entry, "proof");
         if (blank(proof)) {
            issues.add(ValidationIssue.at("unsupported-navigation-proof", entryPath + "/proof",
               "navigation requires explicit interaction or documented-transition evidence"));
         } else if (STATIC_NAVIGATION_PROOFS.contains(proof)) {
            issues.add(ValidationIssue.at("static-image-cannot-prove-navigation",
               entryPath + "/proof",
               "a static image or visible button cannot prove navigation"));
         } else if (!VALID_NAVIGATION_PROOFS.contains(proof)) {
            issues.add(ValidationIssue.at("unsupported-navigation-proof", entryPath + "/proof",
               "unsupported navigation proof: " + proof));
         }
         if (target != null && PAGE_ID.matcher(target).matches() && !pageIds.contains(target)) {
            issues.add(ValidationIssue.at("unknown-navigation-target", entryPath + "/target",
               "navigation target does not identify a page in the matrix: " + target));
         }
      }
   }

   private static String text(JsonNode node, String field) {
      JsonNode value = node.get(field);
      return value != null && value.isTextual() ? value.asText() : null;
   }

   private static boolean blank(String value) {
      return value == null || value.isBlank();
   }

   private record PageContext(int index, List<VariantContext> applicable, Set<String> states,
                              boolean checkCoverage) {
   }

   private record VariantContext(JsonNode node, String path) {
   }
}
