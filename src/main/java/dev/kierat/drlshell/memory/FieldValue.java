package dev.kierat.drlshell.memory;

/**
 * One field of a fact, rendered the way {@link FactCodec#construct} would read it back — the
 * assignment notation D-16 makes the one notation the shell ever prints (US-16's {@code
 * /insert} echo, US-17's no-op comparison, US-20's {@code /facts}). {@code renderedValue} is
 * exactly the text a user could paste into an assignment list's value position: a quoted
 * string, a bare literal, or {@code "null"}.
 */
public record FieldValue(String name, String renderedValue) {}
