package dev.kierat.drlshell.spi;

import org.jspecify.annotations.Nullable;

/**
 * One compile diagnostic, naming the snippet it belongs to - never a resource path.
 *
 * @param snippetId the id of the snippet this failure belongs to, or {@code null} when it cannot
 *     be attributed to any one snippet
 * @param message the diagnostic text
 * @param line the line number, already offset against the snippet's own source rather than the
 *     engine's generated preamble
 * @param column the column number, or {@code null} when none is available
 */
public record BuildFailure(@Nullable Integer snippetId, String message, int line,
        @Nullable Integer column) {}
