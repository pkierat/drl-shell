package dev.kierat.drlshell.definitions;

import java.util.Arrays;
import java.util.Optional;

/**
 * The six top-level DRL construct kinds the shell recognizes.
 *
 * <p>The set is complete even where support is not: input classification must tell apart every
 * recognized construct, including ones the snippet model cannot yet store, so that
 * recognized-but-unsupported input is classified correctly rather than falling through to
 * unknown.
 */
public enum SnippetKind {
    IMPORT,
    GLOBAL,
    DECLARE,
    RULE,
    QUERY,
    FUNCTION;

    /**
     * The singular noun a listing row shows: {@code "type"} for a {@code declare} block, which
     * defines a type rather than a "declare", and each other kind's own DRL keyword. Exhaustive
     * by construction - a seventh kind cannot compile without a label.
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
     * The DRL name space this kind's defined name lives in - what decides whether two snippets
     * sharing a name are the same definition redefined, or two unrelated definitions that merely
     * collide in spelling.
     *
     * <p><b>The rule this encodes: the shell supersedes a name exactly when the engine refuses to
     * let two definitions of it coexist, and never otherwise.</b> Which pairs those are was
     * measured, not assumed, by installing each pair under one name in both orders and reading
     * what the engine says. <b>Exactly two pairs collide:</b>
     *
     * <ul>
     *   <li>{@link #RULE} and {@link #QUERY}, because the engine's own rule listing silently
     *       includes queries. It answers {@code "Duplicate rule name"}.
     *   <li>{@link #DECLARE} and {@link #FUNCTION}, because a DRL function compiles to a holder
     *       class named after the function, colliding with a declared type's generated class. It
     *       answers {@code "New declaration of shell.X can't declare a different set of fields"}.
     * </ul>
     *
     * <p>The remaining eight pairs coexist. <b>The declare/function collision is only visible
     * through a live container:</b> a cold whole-project build of the identical two resources
     * compiles clean. The first measurement taken here was a cold one and got the wrong answer,
     * so the characterization test drives the real path and pins the discrepancy itself, to stop
     * anyone re-measuring it the cheap way.
     *
     * <p>Imports keep a name space of their own here for completeness. An import's supersession
     * is decided on the fully-qualified name instead, for the separate reason the snippet store
     * gives.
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
