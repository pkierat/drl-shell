package dev.kierat.drlshell.spi;

import java.util.List;

/**
 * What running a query produced: its column names, and every matched row rendered against them.
 * Column order is what {@link QueryRow#cells()} is positionally aligned to - the same columns/rows
 * pairing {@code QueryRunner}'s own {@code Matched} result uses today, with each cell already
 * rendered rather than left as a boxed live value ({@code Q-4}).
 */
public record QueryResultSet(List<String> columns, List<QueryRow> rows) {

    public QueryResultSet {
        columns = List.copyOf(columns);
        rows = List.copyOf(rows);
    }
}
