package dev.kierat.drlshell.memory;

/**
 * One field of a fact, paired with its declared type as well as its rendered value — the
 * richer read {@code /facts $N} needs to show "every field ... with declared types"
 * (US-20's own scenario), where {@link FieldValue} alone is not enough. {@code declaredType}
 * is the same simple-name convention {@code Outcome.FieldSpec} already uses for a
 * declaration's own field list (e.g. {@code "String"}, {@code "int"}).
 */
public record FieldDetail(String name, String declaredType, String renderedValue) {}
