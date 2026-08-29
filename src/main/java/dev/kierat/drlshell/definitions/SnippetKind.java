package dev.kierat.drlshell.definitions;

import java.util.Arrays;
import java.util.Optional;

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
    FUNCTION;

    /**
     * The singular noun a listing row shows (US-26): {@code "type"} for {@code DECLARE} — a
     * {@code declare} block defines a <em>type</em>, not a "declare" — {@code "rule"} for
     * every other kind's own DRL keyword. A {@code switch} expression, exhaustive by
     * construction (P-12): a seventh {@code SnippetKind} cannot compile without a label.
     */
    public String label() {
        return switch (this) {
            case IMPORT -> "import";
            case GLOBAL -> "global";
            case DECLARE -> "type";
            case RULE -> "rule";
            case QUERY -> "query";
            case FUNCTION -> "function";
        };
    }

    /**
     * The plural {@code /list <kind>} filter keyword (US-26): {@code "types"} for {@code
     * DECLARE}, not {@code "declares"} — the one mapping that breaks the otherwise-regular
     * "add an s" pattern the other five kinds follow.
     */
    public String filterKeyword() {
        return switch (this) {
            case IMPORT -> "imports";
            case GLOBAL -> "globals";
            case DECLARE -> "types";
            case RULE -> "rules";
            case QUERY -> "queries";
            case FUNCTION -> "functions";
        };
    }

    /** The reverse of {@link #filterKeyword()} — what {@code ListCommand} parses {@code /list <kind>} through. */
    public static Optional<SnippetKind> fromFilterKeyword(String keyword) {
        return Arrays.stream(values()).filter(kind -> kind.filterKeyword().equals(keyword)).findFirst();
    }

    /**
     * The reverse of {@link #label()} — what {@code DropCommand} parses {@code /drop <kind>
     * <name>} through (US-27), a deliberately different vocabulary from {@link
     * #fromFilterKeyword}'s plural one: {@code "type"}, not {@code "types"}, resolves to
     * {@code DECLARE}.
     */
    public static Optional<SnippetKind> fromLabel(String label) {
        return Arrays.stream(values()).filter(kind -> kind.label().equals(label)).findFirst();
    }
}
