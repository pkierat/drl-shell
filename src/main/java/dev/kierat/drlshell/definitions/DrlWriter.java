package dev.kierat.drlshell.definitions;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;

/**
 * {@code /save}'s counterpart to {@link PreambleBuilder}. {@code PreambleBuilder} repeats the
 * active globals into every installed resource, needed because a rule cannot see a global
 * declared in a sibling resource (imports need no such repetition - see that class's own
 * note); an exported file has no such isolation to work around, so this class emits the
 * package line once, then each selected snippet's own verbatim body, in a fixed file order -
 * never {@code PreambleBuilder}'s per-resource repetition.
 *
 * <p>Stateless and kind-agnostic, the same discipline {@code PreambleBuilder} itself follows:
 * this class does not decide which snippets belong in the file, only how to lay out whichever
 * ones a caller ({@code SaveCommand}) already chose.
 *
 * <p><b>Within one kind, {@code snippets} is ordered by {@link SnippetId} (post-M9 review
 * T6), never by the caller's own list order.</b> {@code /save <path> <id> ...} hands this class
 * the explicitly named snippets first and whatever dependency {@code
 * SaveCommand.withMentionedSnippets} pulled in afterward, which can write {@code declare Child
 * extends Parent} before {@code Parent} - a file this class's own "fixed order" promise was
 * supposed to prevent, and one {@code /open} then refuses to read back. This class, not its one
 * caller, owns the ordering promise, so it is the one that must not trust an unordered input.
 *
 * <p><b>And within {@code DECLARE}, id order is not enough either (post-M11 review V2) - see
 * {@link #dependencyOrdered}.</b> An id sort is only a proxy for dependency order, and any
 * redefinition breaks the proxy: redefining a base type after its subtype gives the currently
 * active base a higher id than the type extending it, so even a plain {@code /save <path>} with
 * no ids named wrote a file {@code /open} refused. Declared types are ordered so that a type
 * precedes every other type whose source names it.
 */
public final class DrlWriter {

    /**
     * The exported file's order - package, imports, globals, declares, functions, queries,
     * rules - not {@link SnippetKind#values()}'s declaration order, which places {@code
     * FUNCTION} after {@code QUERY} where this file needs it before.
     */
    private static final List<SnippetKind> EXPORT_ORDER = List.of(
            SnippetKind.IMPORT, SnippetKind.GLOBAL, SnippetKind.DECLARE,
            SnippetKind.FUNCTION, SnippetKind.QUERY, SnippetKind.RULE);

    private DrlWriter() {
    }

    /**
     * Assembles {@code snippets} into one standalone DRL file's text. A kind with nothing in
     * {@code snippets} contributes nothing - no empty section header, the same "report what
     * exists" discipline {@code /list}/{@code /rules} already established for a kind with no
     * installable {@code Snippet} yet.
     */
    public static String write(String packageName, List<Snippet> snippets) {
        List<Snippet> ordered = snippets.stream()
                .sorted(Comparator.comparingInt(snippet -> snippet.id().value()))
                .toList();
        StringBuilder text = new StringBuilder("package ").append(packageName).append(";\n");
        for (SnippetKind kind : EXPORT_ORDER) {
            List<Snippet> ofKind = ordered.stream().filter(snippet -> snippet.kind() == kind).toList();
            for (Snippet snippet : kind == SnippetKind.DECLARE ? dependencyOrdered(ofKind) : ofKind) {
                text.append('\n').append(snippet.verbatimSource()).append('\n');
            }
        }
        return text.toString();
    }

    /**
     * {@code declares}, reordered so that a declared type is written before any other declared
     * type whose own source names it (post-M11 review {@code V2}). Input is already in
     * {@link SnippetId} order, and that order is preserved wherever no dependency forces
     * otherwise, so an export with no inter-type references is byte-for-byte what it always was.
     *
     * <p><b>Why id order alone was not enough.</b> {@code T6} made this class sort by id, which
     * is only a <em>proxy</em> for dependency order: it holds exactly while the type a snippet
     * depends on was defined earlier. A redefinition breaks it - redefining {@code Parent} after
     * {@code Child extends Parent} gives the currently active {@code Parent} a higher id than
     * its own subtype, so the export wrote {@code Child} first and {@code /open} refused the
     * file. Reproduced with a plain {@code /save <path>}, no ids named at all.
     *
     * <p><b>Why this matters for a file that is nonetheless valid DRL.</b> Fed to a compiler
     * whole, the unordered file compiles: DRL is order-independent <em>within one resource</em>,
     * measured. What refuses it is {@code /open}, which submits one definition per resource, so
     * a forward reference reaches {@code RuleBase.checkExtendsClause}'s own pre-check ({@code
     * C-7}) - or, for a field type, the engine's own unresolved-type error - with the
     * dependency not yet installed. The promise this class keeps is therefore "a file this shell
     * writes is one it can read back", which is exactly the property {@code T6} was fixing.
     *
     * <p>A whole-word name scan, not a DRL parse - the same technique {@code
     * SaveCommand.withMentionedSnippets} already uses to decide what {@code /save <ids>} pulls
     * in, and it covers an {@code extends} clause and a field type with one mechanism rather
     * than special-casing {@code extends} alone. A cycle (two types naming each other, reachable
     * by redefining one of them to reference the other) cannot be ordered at all: the loop below
     * emits the lowest-id remaining snippet and moves on, so a cycle degrades to id order rather
     * than looping forever or silently dropping a definition.
     */
    private static List<Snippet> dependencyOrdered(List<Snippet> declares) {
        if (declares.size() < 2) {
            return declares;
        }
        List<Snippet> remaining = new ArrayList<>(declares);
        List<Snippet> result = new ArrayList<>(declares.size());
        while (!remaining.isEmpty()) {
            Snippet next = remaining.stream()
                    .filter(candidate -> remaining.stream()
                            .noneMatch(other -> other != candidate && mentions(candidate, other)))
                    .findFirst()
                    .orElseGet(remaining::getFirst);
            result.add(next);
            remaining.remove(next);
        }
        return result;
    }

    /** Whether {@code snippet}'s own source names {@code other}'s defined type as a whole word. */
    private static boolean mentions(Snippet snippet, Snippet other) {
        return Pattern.compile("\\b" + Pattern.quote(other.definedName()) + "\\b")
                .matcher(snippet.verbatimSource())
                .find();
    }
}
