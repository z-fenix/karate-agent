package io.karatelabs.ext.testflow.analysis.log;

import java.util.ArrayList;
import java.util.List;

/**
 * Deterministic signals extracted from one raw log before any semantic wording.
 *
 * <p>Only level, service, exception term and trace id count as effective categories. Paths and
 * timestamps are preserved for the report but never raise the gate by themselves. Raw values keep
 * their original spelling; nothing is translated, normalized or invented.</p>
 */
public record LogSignals(
   String rawLog,
   List<String> levels,
   List<String> services,
   String errorService,
   List<String> exceptionTerms,
   String exceptionType,
   List<String> rawTraceIds,
   String traceId,
   List<String> paths,
   List<String> timestamps
) {

   public static final String CATEGORY_LEVEL = "level";
   public static final String CATEGORY_SERVICE = "service";
   public static final String CATEGORY_EXCEPTION = "exception";
   public static final String CATEGORY_TRACE = "trace";

   public static final int REQUIRED_CATEGORIES = 3;

   public LogSignals {
      rawLog = rawLog == null ? "" : rawLog;
      levels = levels == null ? List.of() : List.copyOf(levels);
      services = services == null ? List.of() : List.copyOf(services);
      exceptionTerms = exceptionTerms == null ? List.of() : List.copyOf(exceptionTerms);
      rawTraceIds = rawTraceIds == null ? List.of() : List.copyOf(rawTraceIds);
      paths = paths == null ? List.of() : List.copyOf(paths);
      timestamps = timestamps == null ? List.of() : List.copyOf(timestamps);
      exceptionType = exceptionType == null || exceptionType.isBlank()
         ? "待确认" : exceptionType;
   }

   /** Categories with at least one real signal, in the fixed deterministic order. */
   public List<String> signalCategories() {
      List<String> categories = new ArrayList<>();
      if (!levels.isEmpty()) {
         categories.add(CATEGORY_LEVEL);
      }
      if (!services.isEmpty()) {
         categories.add(CATEGORY_SERVICE);
      }
      if (!exceptionTerms.isEmpty()) {
         categories.add(CATEGORY_EXCEPTION);
      }
      if (traceId != null && !traceId.isBlank()) {
         categories.add(CATEGORY_TRACE);
      }
      return List.copyOf(categories);
   }

   public int effectiveCategoryCount() {
      return signalCategories().size();
   }

   /** The deterministic gate: below three categories no root cause or full report is allowed. */
   public boolean semanticWordingAllowed() {
      return effectiveCategoryCount() >= REQUIRED_CATEGORIES;
   }

   public boolean hasTrace() {
      return traceId != null && !traceId.isBlank();
   }

   /** Highest severity level present, or {@code null}. */
   public String highestLevel() {
      int highest = -1;
      String value = null;
      for (String level : levels) {
         int severity = severity(level);
         if (severity > highest) {
            highest = severity;
            value = level;
         }
      }
      return value;
   }

   public String primaryService() {
      if (errorService != null && !errorService.isBlank()) {
         return errorService;
      }
      return services.isEmpty() ? null : services.get(0);
   }

   private static int severity(String level) {
      if (level == null) {
         return -1;
      }
      return switch (level.toUpperCase(java.util.Locale.ROOT)) {
         case "TRACE" -> 0;
         case "DEBUG" -> 1;
         case "INFO" -> 2;
         case "WARN", "WARNING" -> 3;
         case "ERROR", "SEVERE" -> 4;
         case "FATAL", "CRITICAL" -> 5;
         default -> -1;
      };
   }
}
