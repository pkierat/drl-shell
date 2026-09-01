package dev.kierat.drlshell.definitions;

import java.util.List;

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
        StringBuilder text = new StringBuilder("package ").append(packageName).append(";\n");
        for (SnippetKind kind : EXPORT_ORDER) {
            for (Snippet snippet : snippets) {
                if (snippet.kind() == kind) {
                    text.append('\n').append(snippet.verbatimSource()).append('\n');
                }
            }
        }
        return text.toString();
    }
}
