package dev.kierat.drlshell.spi;

import java.util.List;

/**
 * One fact, read: the reference it was addressed by, its type's simple name, and every field
 * already rendered to text. What {@code /facts} and {@code /facts $N} both need, at whichever
 * granularity the caller asked for - a listing and a single-fact inspection differ only in how
 * many of these a command requests, never in shape.
 *
 * <p>Fields arrive pre-rendered rather than as live values on purpose: rendering a value is
 * presentation and stays above this boundary in spirit ({@code cli}'s own concern), but an
 * {@link Engine} is the only side that can resolve a declared type's field order and each field's
 * own declared type, so it renders once, here, rather than handing back an object no caller above
 * it - local or remote - could safely reflect on.
 */
public record FactSnapshot(FactRef ref, String typeName, List<FactSnapshot.Field> fields) {

    public FactSnapshot {
        fields = List.copyOf(fields);
    }

    /** One field of a {@link FactSnapshot}: name, declared type, and its already-rendered value. */
    public record Field(String name, String declaredType, String renderedValue) {}
}
