package dev.kierat.drlshell.engine;

/**
 * Identifies a snippet for the lifetime of the session. Assigned once by {@code
 * cli}'s own {@code SnippetStore}, monotonically, and never reused - an id retrieved via
 * {@code SnippetStore#byId} always refers to the same content, whatever its current
 * {@code SnippetStatus}. Lives here, not with the rest of {@code cli}'s own snippet
 * bookkeeping, because {@link ResourceNamer} and {@link RuleBase} both address a resource by
 * this id directly, and neither may depend on {@code cli} to do so.
 */
public record SnippetId(int value) {

    public SnippetId {
        if (value < 1) {
            throw new IllegalArgumentException("snippet ids start at 1: " + value);
        }
    }
}
