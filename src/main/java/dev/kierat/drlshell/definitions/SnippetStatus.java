package dev.kierat.drlshell.definitions;

/**
 * A snippet's position in its lifecycle.
 *
 * <pre>
 * ACTIVE ──redefined──▶ OVERWRITTEN     retained, shown by /list --all
 *    │
 *    └────/drop───────▶ DROPPED
 * </pre>
 *
 * {@code REJECTED} is deliberately absent: a snippet that failed to compile never enters
 * the store at all (P-6, US-15) — see {@code SnippetStoreTest}'s class Javadoc.
 */
public enum SnippetStatus {
    ACTIVE,
    OVERWRITTEN,
    DROPPED
}
