package dev.kierat.drlshell.spi;

import java.util.List;

/**
 * One row of a {@link QueryResultSet}: one already-rendered cell per column, positionally aligned
 * with {@link QueryResultSet#columns()}. Rendered rather than boxed live values - the same reason
 * {@link FactSnapshot.Field} renders rather than hands back an object: a remote engine's query
 * result cannot carry a Java object this process never loaded the class for.
 */
public record QueryRow(List<String> cells) {

    public QueryRow {
        cells = List.copyOf(cells);
    }
}
