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
     * The DRL name space this kind's own {@code definedName} lives in - what decides whether
     * two snippets sharing a name are the same definition redefined, or two unrelated
     * definitions that merely collide in spelling (post-M11 review {@code V1}).
     *
     * <p><b>The rule this encodes: the shell supersedes exactly when the engine refuses to let
     * two definitions of that name coexist, and never otherwise.</b> Which pairs those are is
     * measured, not assumed - {@code CrossKindNameContractTest} installs each pair under one
     * name, in both orders, and reads what the engine says. <b>Exactly two pairs collide:</b>
     *
     * <ul>
     *   <li>{@link #RULE} and {@link #QUERY} - {@code C-15}'s own consequence ({@code
     *       KiePackage.getRules()} silently includes queries); the engine answers {@code
     *       "Duplicate rule name"}.
     *   <li>{@link #DECLARE} and {@link #FUNCTION} - a DRL function compiles to a holder class
     *       named after the function, which collides with a declared type's own generated
     *       class; the engine answers {@code "New declaration of shell.X can't declare a
     *       different set of fields"}.
     * </ul>
     *
     * <p>The remaining eight pairs coexist. <b>And the {@code DECLARE}/{@code FUNCTION}
     * collision is only visible through a live container</b> - a cold {@code buildAll()} of the
     * identical two resources compiles clean, which is {@code C-1}'s own trap ("a cold {@code
     * buildAll()} shows every half green and proves nothing") reaching a second, unrelated
     * question. The first measurement taken for this method was a cold one and got the wrong
     * answer; the characterization test drives {@code RuleBase} for that reason, and pins the
     * discrepancy itself so nobody re-measures it the cheap way.
     *
     * <p>Before this existed, {@code SnippetStore.activeByName} was kind-agnostic and all ten
     * pairs were treated as colliding, so {@code rule "Person"} silently destroyed a declared
     * type named {@code Person} - reporting it as a redefinition, and leaving that type's live
     * facts with unreadable fields ({@code C-16}). {@code IMPORT} keeps a name space of its own
     * here for completeness; an import's supersession is decided by {@code
     * SnippetStore.activeImportOf} on the fully-qualified name instead, for the separate reason
     * that class's own Javadoc gives.
     */
    public Namespace namespace() {
        return switch (this) {
            case IMPORT -> Namespace.IMPORT;
            case GLOBAL -> Namespace.GLOBAL;
            case DECLARE, FUNCTION -> Namespace.TYPE;
            case RULE, QUERY -> Namespace.RULE;
        };
    }

    /** The name spaces {@link #namespace()} partitions the six kinds into - one per measured collision group. */
    public enum Namespace {
        IMPORT,
        GLOBAL,
        /** Shared by {@link SnippetKind#DECLARE} and {@link SnippetKind#FUNCTION} - see {@link #namespace()}. */
        TYPE,
        /** Shared by {@link SnippetKind#RULE} and {@link SnippetKind#QUERY} - see {@link #namespace()}. */
        RULE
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
