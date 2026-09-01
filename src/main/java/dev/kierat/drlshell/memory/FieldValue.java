package dev.kierat.drlshell.memory;

/**
 * One field of a fact, rendered the way {@link FactCodec#construct} would read it back - the
 * assignment notation is the only notation the shell ever prints, for {@code /insert}'s echo,
 * an update's no-op comparison, and {@code /facts}. {@code renderedValue} is exactly the text
 * a user could paste into an assignment list's value position: a quoted string, a bare
 * literal, or {@code "null"}.
 */
public record FieldValue(String name, String renderedValue) {}
