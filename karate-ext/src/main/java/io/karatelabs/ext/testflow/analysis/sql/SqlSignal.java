package io.karatelabs.ext.testflow.analysis.sql;

import java.util.Objects;

/**
 * One deterministic static SQL risk signal.
 *
 * <p>A signal only records what the supplied SQL text literally contains. It is never evidence
 * that the database actually behaved a certain way; plan/optimizer claims require caller-supplied
 * real plan or volume evidence and remain review items.</p>
 */
public record SqlSignal(
   String kind,
   String category,
   String evidence,
   String risk,
   String riskReason
) {

   public static final String SELECT_STAR = "select-star";
   public static final String NO_WHERE = "no-where";
   public static final String LEADING_WILDCARD_LIKE = "leading-wildcard-like";
   public static final String INDEX_COLUMN_FUNCTION = "index-column-function";
   public static final String IMPLICIT_CONVERSION = "implicit-conversion";
   public static final String DEEP_PAGINATION = "deep-pagination";
   public static final String UNFILTERED_LARGE_JOIN = "unfiltered-large-join";
   public static final String ORDER_BY = "order-by";
   public static final String UPDATE_WITHOUT_WHERE = "update-without-where";
   public static final String DELETE_WITHOUT_WHERE = "delete-without-where";

   public static final String CATEGORY_WRITE = "write";
   public static final String CATEGORY_SCAN = "scan";
   public static final String CATEGORY_INDEX = "index";
   public static final String CATEGORY_JOIN = "join";
   public static final String CATEGORY_SORT = "sort";
   public static final String CATEGORY_PAGINATION = "pagination";

   public SqlSignal {
      Objects.requireNonNull(kind, "kind");
      Objects.requireNonNull(category, "category");
      evidence = evidence == null ? "" : evidence;
      risk = risk == null ? "P2" : risk;
      riskReason = riskReason == null ? "" : riskReason;
   }
}
