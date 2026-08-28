package dev.kierat.drlshell.definitions;

/**
 * The six top-level DRL construct kinds the shell recognises, in the order
 * {@code docs/user-stories.adoc} Epic B and solution-design.adoc D-6 introduce them.
 *
 * <p><b>Correction.</b> When this enum was introduced (task T2) it held only
 * {@code DECLARE}, on the reasoning that a value should not exist without a caller (P-4).
 * That was too narrow: {@link dev.kierat.drlshell.InputClassifier} (task T3)
 * is a real caller that must tell apart every recognised construct — including ones
 * {@link Snippet} cannot yet store — so that recognised-but-unsupported input (a rule, say)
 * is classified correctly rather than falling through to {@code UNKNOWN}. The set below is
 * therefore complete; only {@code DECLARE} has a corresponding {@link Snippet} subtype
 * today, and {@link SnippetStore} has no install method for the rest until the story that
 * owns each one lands.
 */
public enum SnippetKind {
    IMPORT,
    GLOBAL,
    DECLARE,
    RULE,
    QUERY,
    FUNCTION
}
