package io.karatelabs.ext.testflow.analysis.sql;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deterministic static SQL signal detector.
 *
 * <p>It inspects only the supplied SQL text (plus explicit evidence fields for risk thresholds).
 * It opens no connection, executes no SQL/EXPLAIN and never invents SQL from an API name. Input is
 * split into statements on top-level semicolons outside quotes and comments; WHERE/JOIN/filter
 * state is tracked per statement at top level, so a subquery WHERE never satisfies the outer
 * statement and a CTE-prefixed UPDATE/DELETE is still recognized. A detected static construct is
 * not proof of actual optimizer behavior or a certain root cause; plan/volume claims remain
 * evidence-qualified review items.</p>
 */
public final class SqlStaticSignalDetector {

   /** Documented minimum OFFSET treated as “deep pagination”. */
   public static final long DEEP_OFFSET_MINIMUM = 1000L;

   private static final Pattern OPERATION = Pattern.compile(
      "\\b(?:SELECT|UPDATE|DELETE|INSERT|MERGE)\\b");
   private static final Pattern SELECT_STAR = Pattern.compile(
      "\\bSELECT\\s+(?:DISTINCT\\s+)?(?:[A-Z_][A-Z0-9_$]*\\.)?\\*");
   private static final Pattern WHERE = Pattern.compile("\\bWHERE\\b");
   private static final Pattern ORDER_BY = Pattern.compile("\\bORDER\\s+BY\\b");
   private static final Pattern GROUP_BY = Pattern.compile("\\bGROUP\\s+BY\\b");
   private static final Pattern HAVING = Pattern.compile("\\bHAVING\\b");
   private static final Pattern LIMIT = Pattern.compile("\\bLIMIT\\b");
   private static final Pattern JOIN = Pattern.compile("\\bJOIN\\b");
   private static final Pattern CROSS_JOIN = Pattern.compile("\\bCROSS\\s+JOIN\\b");
   private static final Pattern ON_OR_USING = Pattern.compile("\\b(?:ON|USING)\\b");
   private static final Pattern LEADING_WILDCARD = Pattern.compile(
      "(?i)\\bLIKE\\s+(?:'|\")%|\\bLIKE\\s+CONCAT\\s*\\(\\s*(?:'|\")%");
   private static final Pattern INDEX_COLUMN_FUNCTION = Pattern.compile(
      "\\b(?:LOWER|UPPER|SUBSTR|SUBSTRING|TRIM|DATE|YEAR|MONTH|DAY|CAST|CONVERT|"
         + "IFNULL|COALESCE|TO_CHAR|TO_DATE|DATE_FORMAT)\\s*\\(");
   private static final Pattern IMPLICIT_CONVERSION = Pattern.compile(
      "(?:[A-Z_][A-Z0-9_$]*\\.)?[A-Z_][A-Z0-9_$]*\\s*(?:=|<>|!=|<=|>=|<|>)\\s*'\\d+'"
         + "|(?:[A-Z_][A-Z0-9_$]*\\.)?[A-Z_][A-Z0-9_$]*\\s*=\\s*\\d{5,}");
   private static final Pattern DEEP_PAGINATION = Pattern.compile(
      "\\bLIMIT\\s+(\\d+)\\s*,\\s*\\d+|\\bOFFSET\\s+(\\d+)");
   private static final Pattern DIGIT = Pattern.compile("\\d");
   private static final Pattern QPS = Pattern.compile(
      "(?i)(?:\\d+(?:\\.\\d+)?\\s*(?:qps|tps|rps)\\b|\\b(?:qps|tps|rps)\\s*[:=]?\\s*\\d+)");
   private static final Pattern LATENCY = Pattern.compile(
      "(?i)\\d+(?:\\.\\d+)?\\s*(?:ms|毫秒|秒|s|分钟|min)\\b");
   private static final Pattern FILESORT = Pattern.compile("(?i)filesort|external merge");

   public List<SqlSignal> detect(SqlInput input) {
      Objects.requireNonNull(input, "input");
      Evidence evidence = new Evidence(planProvided(input), realVolumeProvided(input),
         qpsProvided(input), latencyProvided(input),
         input.explainResult() == null ? "" : input.explainResult());
      Map<String, SqlSignal> signals = new LinkedHashMap<>();
      for (Statement statement : statements(input.sql())) {
         detectStatement(statement, evidence, signals);
      }
      return List.copyOf(signals.values());
   }

   private static void detectStatement(Statement statement, Evidence evidence,
                                       Map<String, SqlSignal> signals) {
      String upper = statement.masked().toUpperCase(Locale.ROOT);
      String operation = primaryOperation(upper);
      boolean topLevelWhere = topLevelContains(upper, WHERE);

      if ("UPDATE".equals(operation) && !topLevelWhere) {
         add(signals, writeSignal(SqlSignal.UPDATE_WITHOUT_WHERE,
            "UPDATE 语句缺少顶层 WHERE 条件", evidence.any(), statement.original()));
      }
      if ("DELETE".equals(operation) && !topLevelWhere) {
         add(signals, writeSignal(SqlSignal.DELETE_WITHOUT_WHERE,
            "DELETE 语句缺少顶层 WHERE 条件", evidence.any(), statement.original()));
      }
      if ("SELECT".equals(operation)) {
         if (SELECT_STAR.matcher(upper).find()) {
            add(signals, scanSignal(SqlSignal.SELECT_STAR, "使用 SELECT * 读取全部列",
               evidence.any(), matched(statement.original(), upper, SELECT_STAR)));
         }
         if (!topLevelWhere) {
            add(signals, scanSignal(SqlSignal.NO_WHERE,
               "SELECT 语句缺少顶层 WHERE 过滤条件", evidence.any(),
               snippet(statement.original())));
         }
      }
      if (LEADING_WILDCARD.matcher(statement.original()).find()) {
         add(signals, scanSignal(SqlSignal.LEADING_WILDCARD_LIKE,
            "LIKE 使用前置通配符，无法有效使用普通索引", evidence.any(),
            matched(statement.original(), statement.original(), LEADING_WILDCARD)));
      }

      List<Region> regions = clauseRegions(statement.original(), upper);
      for (Region region : regions) {
         if (INDEX_COLUMN_FUNCTION.matcher(region.masked()).find()) {
            add(signals, indexSignal(SqlSignal.INDEX_COLUMN_FUNCTION,
               "WHERE/ORDER BY/GROUP BY/HAVING 中索引列被函数包裹，索引可能无法使用",
               evidence.plan(), snippet(region.original())));
            break;
         }
      }
      for (Region region : regions) {
         if (IMPLICIT_CONVERSION.matcher(region.original().toUpperCase(Locale.ROOT)).find()) {
            add(signals, indexSignal(SqlSignal.IMPLICIT_CONVERSION,
               "列与字面量类型不一致，存在隐式转换候选（需 DDL/列类型确认）",
               evidence.plan(), snippet(region.original())));
            break;
         }
      }

      Matcher pagination = DEEP_PAGINATION.matcher(upper);
      while (pagination.find()) {
         if (isDeepOffset(pagination.group(1) != null
            ? pagination.group(1) : pagination.group(2))) {
            add(signals, new SqlSignal(SqlSignal.DEEP_PAGINATION,
               SqlSignal.CATEGORY_PAGINATION, snippet(pagination.group()),
               evidence.any() ? "P1" : "P2", evidence.any()
                  ? "深分页使用不小于 " + DEEP_OFFSET_MINIMUM + " 的 OFFSET；有真实数据量或 plan "
                     + "证据，标记 P1"
                  : "深分页使用不小于 " + DEEP_OFFSET_MINIMUM + " 的 OFFSET；缺少真实数据量/plan "
                     + "证据，风险保持 P2"));
            break;
         }
      }

      if (topLevelContains(upper, JOIN)
         && (topLevelContains(upper, CROSS_JOIN)
            || !topLevelContains(upper, ON_OR_USING) || !topLevelWhere)) {
         add(signals, new SqlSignal(SqlSignal.UNFILTERED_LARGE_JOIN,
            SqlSignal.CATEGORY_JOIN, snippet(statement.original()),
            evidence.any() ? "P1" : "P2", evidence.any()
               ? "存在无过滤/交叉 JOIN，可能产生大结果集；有真实数据量或 plan 证据，标记 P1"
               : "存在无过滤/交叉 JOIN，可能产生大结果集；缺少真实数据量/plan 证据，风险保持 P2"));
      }
      if (topLevelContains(upper, ORDER_BY)) {
         boolean sortEvidence = evidence.volume()
            || (evidence.plan() && FILESORT.matcher(evidence.planText()).find());
         add(signals, new SqlSignal(SqlSignal.ORDER_BY, SqlSignal.CATEGORY_SORT,
            matched(statement.original(), upper, ORDER_BY),
            sortEvidence ? "P1" : "P2", sortEvidence
               ? "检测到 ORDER BY；真实 plan/数据量证据支持排序风险，标记 P1"
               : "检测到 ORDER BY；缺少真实 plan/数据量证据，不能断言 filesort，风险保持 P2"));
      }
   }

   private static void add(Map<String, SqlSignal> signals, SqlSignal signal) {
      signals.putIfAbsent(signal.kind(), signal);
   }

   private static SqlSignal writeSignal(String kind, String description, boolean evidence,
                                        String text) {
      return new SqlSignal(kind, SqlSignal.CATEGORY_WRITE, snippet(text),
         evidence ? "P0" : "P2", evidence
            ? description + "；已提供真实数据量/QPS/延迟/plan 证据，需 P0 优先人工复核"
            : description + "；缺少真实数据量/QPS/延迟/plan 证据，风险保持 P2，不能升级");
   }

   private static SqlSignal scanSignal(String kind, String description, boolean evidence,
                                       String evidenceText) {
      return new SqlSignal(kind, SqlSignal.CATEGORY_SCAN, evidenceText,
         evidence ? "P1" : "P2", evidence
            ? description + "；有真实数据量或 plan 证据，标记 P1"
            : description + "；缺少真实数据量/plan 证据，风险保持 P2");
   }

   private static SqlSignal indexSignal(String kind, String description, boolean plan,
                                        String evidenceText) {
      return new SqlSignal(kind, SqlSignal.CATEGORY_INDEX, evidenceText,
         plan ? "P1" : "P2", plan
            ? description + "；已提供 plan 证据，标记 P1"
            : description + "；需 DDL/index 与 EXPLAIN 验证，风险保持 P2");
   }

   // ------------------------------------------------------------------
   // Statement tokenization and top-level clause scanning
   // ------------------------------------------------------------------

   /**
    * Splits SQL on top-level semicolons outside quotes/comments. {@code original} keeps quoted
    * literals (comments blanked); {@code masked} blanks quoted/comment characters so keyword,
    * parenthesis and separator scanning cannot be confused by inert data. Both keep the same
    * length so clause regions can be read from either.
    */
   private static List<Statement> statements(String sql) {
      List<Statement> statements = new ArrayList<>();
      StringBuilder original = new StringBuilder();
      StringBuilder masked = new StringBuilder();
      int depth = 0;
      int i = 0;
      while (i < sql.length()) {
         char c = sql.charAt(i);
         if (c == '-' && i + 1 < sql.length() && sql.charAt(i + 1) == '-') {
            while (i < sql.length() && sql.charAt(i) != '\n') {
               original.append(' ');
               masked.append(' ');
               i++;
            }
            continue;
         }
         if (c == '/' && i + 1 < sql.length() && sql.charAt(i + 1) == '*') {
            original.append("  ");
            masked.append("  ");
            i += 2;
            while (i < sql.length()) {
               if (sql.charAt(i) == '*' && i + 1 < sql.length()
                  && sql.charAt(i + 1) == '/') {
                  original.append("  ");
                  masked.append("  ");
                  i += 2;
                  break;
               }
               original.append(' ');
               masked.append(' ');
               i++;
            }
            continue;
         }
         if (c == '\'' || c == '"' || c == '`') {
            char quote = c;
            original.append(c);
            masked.append(' ');
            i++;
            while (i < sql.length()) {
               char d = sql.charAt(i);
               if (d == '\\' && i + 1 < sql.length()) {
                  original.append(d).append(sql.charAt(i + 1));
                  masked.append("  ");
                  i += 2;
                  continue;
               }
               original.append(d);
               masked.append(' ');
               if (d == quote) {
                  if (i + 1 < sql.length() && sql.charAt(i + 1) == quote) {
                     original.append(quote);
                     masked.append(' ');
                     i += 2;
                     continue;
                  }
                  i++;
                  break;
               }
               i++;
            }
            continue;
         }
         if (c == ';' && depth == 0) {
            addStatement(statements, original, masked);
            original.setLength(0);
            masked.setLength(0);
            depth = 0;
            i++;
            continue;
         }
         if (c == '(') {
            depth++;
         } else if (c == ')' && depth > 0) {
            depth--;
         }
         original.append(c);
         masked.append(c);
         i++;
      }
      addStatement(statements, original, masked);
      return statements;
   }

   private static void addStatement(List<Statement> statements, StringBuilder original,
                                    StringBuilder masked) {
      if (original.toString().trim().isEmpty()) {
         return;
      }
      statements.add(new Statement(original.toString(), masked.toString()));
   }

   private static String primaryOperation(String masked) {
      Matcher matcher = OPERATION.matcher(masked);
      while (matcher.find()) {
         if (depthAt(masked, matcher.start()) == 0) {
            return matcher.group();
         }
      }
      return null;
   }

   private static int depthAt(String masked, int end) {
      int depth = 0;
      for (int i = 0; i < end && i < masked.length(); i++) {
         char c = masked.charAt(i);
         if (c == '(') {
            depth++;
         } else if (c == ')' && depth > 0) {
            depth--;
         }
      }
      return depth;
   }

   private static boolean topLevelContains(String masked, Pattern pattern) {
      Matcher matcher = pattern.matcher(masked);
      while (matcher.find()) {
         if (depthAt(masked, matcher.start()) == 0) {
            return true;
         }
      }
      return false;
   }

   private static List<Region> clauseRegions(String original, String masked) {
      List<Start> starts = new ArrayList<>();
      addStarts(starts, masked, WHERE);
      addStarts(starts, masked, ORDER_BY);
      addStarts(starts, masked, GROUP_BY);
      addStarts(starts, masked, HAVING);
      addStarts(starts, masked, LIMIT);
      starts.sort(Comparator.comparingInt(Start::index));
      List<Region> regions = new ArrayList<>();
      for (int i = 0; i < starts.size(); i++) {
         Start start = starts.get(i);
         if (start.pattern() == LIMIT) {
            continue;
         }
         int end = i + 1 < starts.size() ? starts.get(i + 1).index() : masked.length();
         if (end <= start.index()) {
            continue;
         }
         regions.add(new Region(original.substring(start.index(), end),
            masked.substring(start.index(), end)));
      }
      return regions;
   }

   private static void addStarts(List<Start> starts, String masked, Pattern pattern) {
      Matcher matcher = pattern.matcher(masked);
      while (matcher.find()) {
         if (depthAt(masked, matcher.start()) == 0) {
            starts.add(new Start(matcher.start(), pattern));
         }
      }
   }

   private static boolean isDeepOffset(String digits) {
      if (digits == null || digits.isEmpty()) {
         return false;
      }
      try {
         return new BigInteger(digits)
            .compareTo(BigInteger.valueOf(DEEP_OFFSET_MINIMUM)) >= 0;
      } catch (NumberFormatException e) {
         return false;
      }
   }

   private static String matched(String text, String upper, Pattern pattern) {
      Matcher matcher = pattern.matcher(upper);
      if (!matcher.find()) {
         return snippet(text);
      }
      int end = Math.min(text.length(), matcher.end() + 40);
      return snippet(text.substring(matcher.start(), end));
   }

   private static String snippet(String text) {
      String value = text == null ? "" : text.replaceAll("\\s+", " ").trim();
      return value.length() <= 160 ? value : value.substring(0, 160);
   }

   // ------------------------------------------------------------------
   // Evidence thresholds
   // ------------------------------------------------------------------

   /** Real table volume evidence: a numeric volume with explicit size/row/byte units. */
   public static boolean realVolumeProvided(SqlInput input) {
      String value = input.dataVolume();
      if (value == null || value.isBlank() || !DIGIT.matcher(value).find()) {
         return false;
      }
      String lower = value.toLowerCase(Locale.ROOT);
      if (lower.contains("万") || lower.contains("亿") || lower.contains("行")
         || lower.contains("条") || lower.contains("记录") || lower.contains("row")
         || lower.contains("record") || lower.contains("gb") || lower.contains("mb")
         || lower.contains("tb") || lower.contains("kb")) {
         return true;
      }
      return value.replaceAll("[^0-9]", "").length() >= 4;
   }

   /** Real QPS evidence in the explicit volume/symptom inputs. */
   public static boolean qpsProvided(SqlInput input) {
      String evidence = value(input.dataVolume()) + " " + value(input.symptom());
      return QPS.matcher(evidence).find();
   }

   /** Real latency evidence in the explicit volume/symptom inputs. */
   public static boolean latencyProvided(SqlInput input) {
      String evidence = value(input.dataVolume()) + " " + value(input.symptom());
      return LATENCY.matcher(evidence).find();
   }

   /** A real plan exists only when has_explain=true and a nonblank explain_result was supplied. */
   public static boolean planProvided(SqlInput input) {
      return Boolean.TRUE.equals(input.hasExplain())
         && input.explainResult() != null && !input.explainResult().isBlank();
   }

   private static String value(String value) {
      return value == null ? "" : value;
   }

   private record Statement(String original, String masked) {
   }

   private record Start(int index, Pattern pattern) {
   }

   private record Region(String original, String masked) {
   }

   private record Evidence(boolean plan, boolean volume, boolean qps, boolean latency,
                           String planText) {

      private boolean any() {
         return plan || volume || qps || latency;
      }
   }
}
