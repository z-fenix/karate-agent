package io.karatelabs.ext.testflow.analysis.log;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Extracts log signals deterministically and before any semantic wording.
 *
 * <p>It only reads text. It has no model, network, database, tracker or shell capability, and it
 * never executes anything found in the log. Raw matched values are preserved verbatim.</p>
 */
public final class LogSignalExtractor {

   private static final Pattern LEVEL = Pattern.compile(
      "\\b(TRACE|DEBUG|INFO|WARN|WARNING|ERROR|FATAL|SEVERE|CRITICAL)\\b");

   private static final Pattern SERVICE_KEYED = Pattern.compile(
      "(?i)\\b(?:service|service[_ ]?name|source[_ ]?service|downstream[_ ]?service|app|"
         + "application|component|logger)\\s*[=:]\\s*[\"']?([A-Za-z0-9_.\\-]+)[\"']?");

   private static final Pattern SERVICE_TOKEN = Pattern.compile(
      "(?i)\\b([a-z][a-z0-9]*(?:[-_.][a-z0-9]+)*-(?:service|svc))\\b");

   private static final Pattern EXCEPTION_CLASS = Pattern.compile(
      "\\b(?:[a-z_$][a-z0-9_$]*\\.)*[A-Z][A-Za-z0-9_$]*(?:Exception|Error|Throwable)\\b");

   private static final List<Pattern> EXCEPTION_KEYWORDS = List.of(
      Pattern.compile("(?i)duplicate key"),
      Pattern.compile("(?i)lock wait timeout(?: exceeded)?"),
      Pattern.compile("(?i)deadlock"),
      Pattern.compile("(?i)out of memory"),
      Pattern.compile("(?i)connection refused"),
      Pattern.compile("(?i)connection reset(?: by peer)?"),
      Pattern.compile("(?i)read timed out"),
      Pattern.compile("(?i)timed out"),
      Pattern.compile("(?i)timeout"),
      Pattern.compile("(?i)permission denied"),
      Pattern.compile("(?i)access denied"),
      Pattern.compile("(?i)consumer error"),
      Pattern.compile("(?i)retry exhausted"),
      Pattern.compile("(?i)send failed"),
      Pattern.compile("(?i)update order status failed"));

   private static final Pattern TRACE = Pattern.compile(
      "(?i)\\b(?:trace(?:[_\\-]?id)?|request(?:[_\\-]?id)?|span(?:[_\\-]?id)?)"
         + "\\s*[=:]\\s*[\"']?([A-Za-z0-9_.\\-]{4,})[\"']?");

   private static final Pattern HTTP_PATH = Pattern.compile(
      "(?i)\\b(?:GET|POST|PUT|DELETE|PATCH|HEAD|OPTIONS)\\s+(/[^\\s,;|]+)");

   private static final Pattern API_PATH = Pattern.compile(
      "\\b(/api/[A-Za-z0-9_./{}\\-]+)");

   private static final Pattern TIMESTAMP = Pattern.compile(
      "\\b\\d{4}-\\d{2}-\\d{2}[T ]\\d{2}:\\d{2}:\\d{2}(?:[.,]\\d+)?"
         + "(?:Z|[+-]\\d{2}:?\\d{2})?\\b");

   /** Extracts signals from the raw log alone. */
   public LogSignals extract(String rawLog) {
      return extract(rawLog, null);
   }

   /**
    * Extracts raw signals and uses an explicitly supplied trace id only when the raw log has
    * none. The explicit id is never added to the raw trace id list.
    */
   public LogSignals extract(String rawLog, String explicitTraceId) {
      String text = rawLog == null ? "" : rawLog;
      List<String> levels = matches(LEVEL, text, 1);
      List<String> services = services(text);
      List<String> exceptionTerms = exceptionTerms(text);
      List<String> rawTraceIds = matches(TRACE, text, 1);
      String traceId = rawTraceIds.isEmpty() ? blankToNull(explicitTraceId)
         : rawTraceIds.get(0);
      List<String> paths = paths(text);
      List<String> timestamps = matches(TIMESTAMP, text, 0);
      String errorService = errorService(text);
      String exceptionType = classify(text);
      return new LogSignals(text, levels, services, errorService, exceptionTerms,
         exceptionType, rawTraceIds, traceId, paths, timestamps);
   }

   private static List<String> services(String text) {
      Set<String> values = new LinkedHashSet<>(matches(SERVICE_KEYED, text, 1));
      values.addAll(matches(SERVICE_TOKEN, text, 1));
      return List.copyOf(values);
   }

   private static List<String> exceptionTerms(String text) {
      Set<String> values = new LinkedHashSet<>();
      for (Pattern keyword : EXCEPTION_KEYWORDS) {
         addMatches(values, keyword, text);
      }
      addMatches(values, EXCEPTION_CLASS, text);
      return List.copyOf(values);
   }

   private static List<String> paths(String text) {
      Set<String> values = new LinkedHashSet<>(matches(HTTP_PATH, text, 1));
      values.addAll(matches(API_PATH, text, 1));
      return List.copyOf(values);
   }

   /**
    * The service on the first high-severity or exception-bearing line, or {@code null}. Services
    * are never guessed from a line without a service token.
    */
   private static String errorService(String text) {
      for (String line : text.split("\\R")) {
         String level = firstMatch(LEVEL, line);
         boolean highSeverity = level != null && severity(level) >= 3;
         boolean hasException = !exceptionTerms(line).isEmpty();
         if (!highSeverity && !hasException) {
            continue;
         }
         List<String> lineServices = services(line);
         if (!lineServices.isEmpty()) {
            return lineServices.get(0);
         }
      }
      return null;
   }

   /**
    * Deterministic exception classification. Specific database/cache/MQ categories win over the
    * generic timeout category; anything unrecognized stays {@code 待确认}.
    */
   static String classify(String text) {
      String haystack = text.toLowerCase(Locale.ROOT);
      if (haystack.contains("duplicate key")) {
         return "数据库唯一键冲突";
      }
      if (haystack.contains("lock wait timeout")) {
         return "数据库锁等待超时";
      }
      if (haystack.contains("deadlock")) {
         return "数据库死锁";
      }
      if (haystack.contains("redis")
         && (haystack.contains("timeout") || haystack.contains("timed out"))) {
         return "缓存超时";
      }
      if (haystack.contains("redis")) {
         return "缓存异常";
      }
      if (haystack.contains("connection refused")) {
         return "网络连接拒绝";
      }
      if (haystack.contains("connection reset")) {
         return "网络连接重置";
      }
      if (haystack.contains("sockettimeoutexception")
         || haystack.contains("read timed out")
         || haystack.contains("timed out")
         || haystack.contains("timeout")) {
         return "网络超时";
      }
      if (haystack.contains("out of memory") || haystack.contains("outofmemoryerror")) {
         return "内存不足";
      }
      if (haystack.contains("nullpointer")) {
         return "系统异常";
      }
      if (haystack.contains("permission denied") || haystack.contains("access denied")
         || haystack.contains("unauthorized") || haystack.contains("forbidden")) {
         return "权限异常";
      }
      if (haystack.contains("consumer error") || haystack.contains("retry exhausted")
         || haystack.contains("send failed") || haystack.contains("mq ")) {
         return "MQ 异常";
      }
      if (haystack.contains("update order status failed") || haystack.contains("库存不足")
         || haystack.contains("状态非法")) {
         return "业务异常";
      }
      return "待确认";
   }

   private static int severity(String level) {
      return switch (level.toUpperCase(Locale.ROOT)) {
         case "TRACE" -> 0;
         case "DEBUG" -> 1;
         case "INFO" -> 2;
         case "WARN", "WARNING" -> 3;
         case "ERROR", "SEVERE" -> 4;
         case "FATAL", "CRITICAL" -> 5;
         default -> -1;
      };
   }

   private static List<String> matches(Pattern pattern, String text, int group) {
      List<String> values = new ArrayList<>();
      Set<String> seen = new LinkedHashSet<>();
      Matcher matcher = pattern.matcher(text);
      while (matcher.find()) {
         String value = matcher.group(group);
         if (value != null && !value.isBlank() && seen.add(value)) {
            values.add(value);
         }
      }
      return values;
   }

   private static void addMatches(Set<String> values, Pattern pattern, String text) {
      Matcher matcher = pattern.matcher(text);
      while (matcher.find()) {
         String value = matcher.group();
         if (!value.isBlank()) {
            values.add(value);
         }
      }
   }

   private static String firstMatch(Pattern pattern, String text) {
      Matcher matcher = pattern.matcher(text);
      return matcher.find() ? matcher.group(1) : null;
   }

   private static String blankToNull(String value) {
      return value == null || value.isBlank() ? null : value;
   }
}
