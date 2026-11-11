package io.karatelabs.ext.testflow.analysis.sql;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deterministic static SQL signal detector.
 *
 * <p>It inspects only the supplied SQL text (plus explicit evidence fields for risk thresholds).
 * It opens no connection, executes no SQL/EXPLAIN and never invents SQL from an API name. A
 * detected static construct is not proof of actual optimizer behavior or a certain root cause;
 * plan/volume claims remain evidence-qualified review items.</p>
 */
public final class SqlStaticSignalDetector {

   private static final Pattern SELECT = Pattern.compile("\\bSELECT\\b");
   private static final Pattern SELECT_STAR = Pattern.compile(
      "\\bSELECT\\s+(?:DISTINCT\\s+)?(?:[A-Z_][A-Z0-9_$]*\\.)?\\*");
   private static final Pattern WHERE = Pattern.compile("\\bWHERE\\b");
   private static final Pattern UPDATE_STATEMENT = Pattern.compile(
      "(?:^|;)\\s*UPDATE\\b");
   private static final Pattern DELETE_STATEMENT = Pattern.compile(
      "(?:^|;)\\s*DELETE\\b");
   private static final Pattern LEADING_WILDCARD = Pattern.compile(
      "\\bLIKE\\s+(?:'|\")%|\\bLIKE\\s+CONCAT\\s*\\(\\s*(?:'|\")%");
   private static final Pattern INDEX_COLUMN_FUNCTION = Pattern.compile(
      "\\b(?:LOWER|UPPER|SUBSTR|SUBSTRING|TRIM|DATE|YEAR|MONTH|DAY|CAST|CONVERT|"
         + "IFNULL|COALESCE|TO_CHAR|TO_DATE|DATE_FORMAT)\\s*\\(");
   private static final Pattern IMPLICIT_CONVERSION = Pattern.compile(
      "(?:[A-Z_][A-Z0-9_$]*\\.)?[A-Z_][A-Z0-9_$]*\\s*(?:=|<>|!=|<=|>=|<|>)\\s*'\\d+'"
         + "|(?:[A-Z_][A-Z0-9_$]*\\.)?[A-Z_][A-Z0-9_$]*\\s*=\\s*\\d{5,}");
   private static final Pattern DEEP_PAGINATION = Pattern.compile(
      "\\bLIMIT\\s+(\\d+)\\s*,\\s*\\d+|\\bOFFSET\\s+(\\d+)");
   private static final Pattern LIMIT_OR_END = Pattern.compile(
      "\\bLIMIT\\b|\\bGROUP\\s+BY\\b|\\bORDER\\s+BY\\b|;|$");
   private static final Pattern JOIN = Pattern.compile("\\bJOIN\\b");
   private static final Pattern CROSS_JOIN = Pattern.compile("\\bCROSS\\s+JOIN\\b");
   private static final Pattern ON_OR_USING = Pattern.compile("\\b(?:ON|USING)\\b");
   private static final Pattern ORDER_BY = Pattern.compile("\\bORDER\\s+BY\\b");
   private static final Pattern DIGIT = Pattern.compile("\\d");
   private static final Pattern QPS = Pattern.compile(
      "(?i)(?:\\d+(?:\\.\\d+)?\\s*(?:qps|tps|rps)\\b|\\b(?:qps|tps|rps)\\s*[:=]?\\s*\\d+)");
   private static final Pattern LATENCY = Pattern.compile(
      "(?i)\\d+(?:\\.\\d+)?\\s*(?:ms|毫秒|秒|s|分钟|min)\\b");
   private static final Pattern FILESORT = Pattern.compile("(?i)filesort|external merge");

   public List<SqlSignal> detect(SqlInput input) {
      Objects.requireNonNull(input, "input");
      String text = stripComments(input.sql());
      String upper = text.toUpperCase(Locale.ROOT);
      boolean where = WHERE.matcher(upper).find();
      boolean select = SELECT.matcher(upper).find();
      boolean update = UPDATE_STATEMENT.matcher(upper).find();
      boolean delete = DELETE_STATEMENT.matcher(upper).find();
      boolean anyEvidence = planProvided(input) || realVolumeProvided(input)
         || qpsProvided(input) || latencyProvided(input);

      List<SqlSignal> signals = new ArrayList<>();
      if (update && !where) {
         signals.add(writeSignal(SqlSignal.UPDATE_WITHOUT_WHERE, "UPDATE 语句缺少 WHERE 条件",
            anyEvidence, text));
      }
      if (delete && !where) {
         signals.add(writeSignal(SqlSignal.DELETE_WITHOUT_WHERE, "DELETE 语句缺少 WHERE 条件",
            anyEvidence, text));
      }
      if (select && SELECT_STAR.matcher(upper).find()) {
         signals.add(scanSignal(SqlSignal.SELECT_STAR, "使用 SELECT * 读取全部列",
            anyEvidence, matched(text, upper, SELECT_STAR)));
      }
      if (select && !where) {
         signals.add(scanSignal(SqlSignal.NO_WHERE, "SELECT 语句缺少 WHERE 过滤条件",
            anyEvidence, snippet(text)));
      }
      if (LEADING_WILDCARD.matcher(upper).find()) {
         signals.add(scanSignal(SqlSignal.LEADING_WILDCARD_LIKE,
            "LIKE 使用前置通配符，无法有效使用普通索引",
            anyEvidence, matched(text, upper, LEADING_WILDCARD)));
      }
      String conditionRegion = conditionRegion(upper);
      if (INDEX_COLUMN_FUNCTION.matcher(conditionRegion).find()) {
         signals.add(indexSignal(SqlSignal.INDEX_COLUMN_FUNCTION,
            "WHERE/ORDER BY 中索引列被函数包裹，索引可能无法使用",
            planProvided(input), matched(text, upper, INDEX_COLUMN_FUNCTION)));
      }
      if (IMPLICIT_CONVERSION.matcher(conditionRegion).find()) {
         signals.add(indexSignal(SqlSignal.IMPLICIT_CONVERSION,
            "列与字面量类型不一致，存在隐式转换候选（需 DDL/列类型确认）",
            planProvided(input), matched(text, upper, IMPLICIT_CONVERSION)));
      }
      Matcher pagination = DEEP_PAGINATION.matcher(upper);
      if (pagination.find() && deepOffset(pagination) > 0) {
         signals.add(new SqlSignal(SqlSignal.DEEP_PAGINATION, SqlSignal.CATEGORY_PAGINATION,
            snippet(pagination.group()), thresholdRisk(anyEvidence), thresholdReason(
               "深分页使用较大的 OFFSET", anyEvidence)));
      }
      if (JOIN.matcher(upper).find()
         && (CROSS_JOIN.matcher(upper).find()
            || !ON_OR_USING.matcher(upper).find() || !where)) {
         signals.add(new SqlSignal(SqlSignal.UNFILTERED_LARGE_JOIN, SqlSignal.CATEGORY_JOIN,
            snippet(text), thresholdRisk(anyEvidence), thresholdReason(
               "存在无过滤/交叉 JOIN，可能产生大结果集", anyEvidence)));
      }
      if (ORDER_BY.matcher(upper).find()) {
         boolean sortEvidence = realVolumeProvided(input)
            || (planProvided(input) && FILESORT.matcher(input.explainResult()).find());
         signals.add(new SqlSignal(SqlSignal.ORDER_BY, SqlSignal.CATEGORY_SORT,
            matched(text, upper, ORDER_BY),
            sortEvidence ? "P1" : "P2", sortEvidence
               ? "检测到 ORDER BY；真实 plan/数据量证据支持排序风险，标记 P1"
               : "检测到 ORDER BY；缺少真实 plan/数据量证据，不能断言 filesort，风险保持 P2"));
      }
      return List.copyOf(signals);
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

   private static String thresholdRisk(boolean evidence) {
      return evidence ? "P1" : "P2";
   }

   private static String thresholdReason(String description, boolean evidence) {
      return evidence
         ? description + "；有真实数据量或 plan 证据，标记 P1"
         : description + "；缺少真实数据量/plan 证据，风险保持 P2";
   }

   /** The WHERE/ORDER/GROUP region used for function and implicit-conversion candidates. */
   private static String conditionRegion(String upper) {
      int start = upper.indexOf("WHERE");
      int order = upper.indexOf("ORDER BY");
      if (start < 0 || (order >= 0 && order < start)) {
         start = order;
      }
      if (start < 0) {
         return "";
      }
      Matcher end = LIMIT_OR_END.matcher(upper);
      end.region(start + 1, upper.length());
      int stop = end.find() ? end.start() : upper.length();
      return upper.substring(start, stop);
   }

   private static int deepOffset(Matcher matcher) {
      String offset = matcher.group(1) != null ? matcher.group(1) : matcher.group(2);
      try {
         return Integer.parseInt(offset);
      } catch (NumberFormatException e) {
         return 0;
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

   private static String stripComments(String sql) {
      String withoutBlock = sql.replaceAll("(?s)/\\*.*?\\*/", " ");
      return withoutBlock.replaceAll("(?m)--[^\\n]*", " ");
   }

   /** Real table volume evidence: a numeric volume with an explicit size/row unit. */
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
}
