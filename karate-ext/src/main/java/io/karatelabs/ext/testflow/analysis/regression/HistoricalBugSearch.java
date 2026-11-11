package io.karatelabs.ext.testflow.analysis.regression;

/**
 * Deterministic historical-Bug search boundary.
 *
 * <p>Production uses {@link LocalHistoricalBugSearch}, which only reads the explicitly supplied
 * in-memory library. No implementation may contact a tracker, database or network.</p>
 */
public interface HistoricalBugSearch {

   HistoricalSearchResult search(HistoricalQuery query);
}
