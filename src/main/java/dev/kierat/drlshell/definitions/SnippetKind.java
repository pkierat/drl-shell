package dev.kierat.drlshell.definitions;

import java.util.Arrays;
import java.util.Optional;

/**
 * The six top-level DRL construct kinds the shell recognizes.
 *
 * <p>The set is complete even where support is not: {@link
 * dev.kierat.drlshell.InputClassifier} must tell apart every recognized
 * construct - including ones {@link Snippet} cannot yet store - so that recognized-but-
 * unsupported input (a rule, say) is classified correctly rather than falling through to
 * {@code UNKNOWN}. A kind can exist here before {@link Snippet} has a corresponding subtype
 * for it or {@link SnippetStore} has an install method for it.
 */
public enum SnippetKind {
    IMPORT,
    GLOBAL,
    DECLARE,
    RULE,
    QUERY,
    FUNCTION;

    /**
     * The singular noun a listing row shows: {@code "type"} for {@code DECLARE} - a
     * {@code declare} block defines a <em>type</em>, not a "declare" - {@code "rule"} for
     * every other kind's own DRL keyword. A {@code switch} expression, exhaustive by
     * construction: a seventh {@code SnippetKind} cannot compile without a label.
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
     * The plural {@code /list <kind>} filter keyword: {@code "types"} for {@code DECLARE}, not
     * {@code "declares"} - the one mapping that breaks the otherwise-regular "add an s"
     * pattern the other five kinds follow.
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

    /** The reverse of {@link #filterKeyword()} - what {@code ListCommand} parses {@code /list <kind>} through. */
    public static Optional<SnippetKind> fromFilterKeyword(String keyword) {
        return Arrays.stream(values()).filter(kind -> kind.filterKeyword().equals(keyword)).findFirst();
    }

    /**
     * The reverse of {@link #label()} - what {@code DropCommand} parses {@code /drop <kind>
     * <name>} through, a deliberately different vocabulary from {@link #fromFilterKeyword}'s
     * plural one: {@code "type"}, not {@code "types"}, resolves to {@code DECLARE}.
     */
    public static Optional<SnippetKind> fromLabel(String label) {
        return Arrays.stream(values()).filter(kind -> kind.label().equals(label)).findFirst();
    }
}
