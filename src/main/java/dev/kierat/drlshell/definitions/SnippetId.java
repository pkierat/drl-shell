package dev.kierat.drlshell.definitions;

/**
 * Identifies a snippet for the lifetime of the session. Assigned once by
 * {@link SnippetStore}, monotonically, and never reused — an id retrieved via
 * {@link SnippetStore#byId} always refers to the same content, whatever its current
 * {@link SnippetStatus}.
 */
public record SnippetId(int value) {

    public SnippetId {
        if (value < 1) {
            throw new IllegalArgumentException("snippet ids start at 1: " + value);
        }
    }
}
