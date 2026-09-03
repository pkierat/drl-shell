package dev.kierat.drlshell.definitions;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;

/**
 * {@code /save}'s counterpart to {@link PreambleBuilder}. The preamble builder repeats the active
 * globals into every installed resource, because a rule cannot see a global declared in a sibling
 * resource. An exported file has no such isolation to work around, so this class emits the
 * package line once and then each selected snippet's verbatim body, in a fixed file order.
 *
 * <p>Stateless and kind-agnostic. It does not decide which snippets belong in the file, only how
 * to lay out whichever ones the caller already chose.
 *
 * <p><b>Within one kind, snippets are ordered by id, never by the caller's list order.</b> The
 * caller hands over the explicitly named snippets first and whatever dependency it pulled in
 * afterward, which can write a subtype before the type it extends - a file this class's own fixed
 * order was supposed to prevent, and one {@code /open} then refuses to read back. This class, not
 * its caller, owns the ordering promise, so it is the one that must not trust an unordered input.
 *
 * <p><b>And for declared types, id order is not enough either - see
 * {@link #dependencyOrdered}.</b>
 */
public final class DrlWriter {

    /**
     * The exported file's order: package, imports, globals, declares, functions, queries, rules.
     * Not the enum's declaration order, which places functions after queries where this file
     * needs them before.
     */
    private static final List<SnippetKind> EXPORT_ORDER = List.of(
            SnippetKind.IMPORT, SnippetKind.GLOBAL, SnippetKind.DECLARE,
            SnippetKind.FUNCTION, SnippetKind.QUERY, SnippetKind.RULE);

    private DrlWriter() {
    }

    /**
     * Assembles {@code snippets} into one standalone DRL file's text. A kind with nothing to
     * contribute produces nothing - no empty section header.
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
     * type whose source names it. Input is already in id order, and that order is preserved
     * wherever no dependency forces otherwise, so an export with no inter-type references is
     * byte-for-byte what it always was.
     *
     * <p><b>Why id order alone is not enough.</b> It is only a <em>proxy</em> for dependency
     * order, holding exactly while the type a snippet depends on was defined earlier. Any
     * redefinition breaks it: redefining a base type after its subtype gives the currently active
     * base a higher id than the type extending it, so the export writes the subtype first.
     *
     * <p><b>Why this matters for a file that is nonetheless valid DRL.</b> Fed to a compiler
     * whole, the unordered file compiles - DRL is order-independent within one resource, measured.
     * What refuses it is {@code /open}, which submits one definition per resource, so a forward
     * reference reaches the extends-clause pre-check, or the engine's own unresolved-type error,
     * with the dependency not yet installed. The promise this class keeps is that a file this
     * shell writes is one it can read back.
     *
     * <p>A whole-word name scan, not a DRL parse. It covers an {@code extends} clause and a
     * forward field type with one mechanism rather than special-casing {@code extends} alone. A
     * cycle - two types naming each other, reachable by redefining one to reference the other -
     * cannot be ordered at all, so the loop emits the lowest-id remaining snippet and moves on:
     * a cycle degrades to id order rather than looping forever or dropping a definition.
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

    /** Whether {@code snippet}'s source names {@code other}'s defined type as a whole word. */
    private static boolean mentions(Snippet snippet, Snippet other) {
        return Pattern.compile("\\b" + Pattern.quote(other.definedName()) + "\\b")
                .matcher(snippet.verbatimSource())
                .find();
    }
}
