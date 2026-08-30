package dev.kierat.drlshell.definitions;

import java.util.List;

/**
 * {@code /save} (US-29): {@link PreambleBuilder}'s inverse (solution-design.adoc D-3's own
 * amendment). {@code PreambleBuilder} repeats the active globals into every
 * installed resource, forced by C-1's sibling-resource isolation (imports need no such
 * repetition — see that class's own correction note); an exported file has no
 * such isolation to work around, so this class emits the package line once, then each
 * selected snippet's own verbatim body, in the story's own file order — never
 * {@code PreambleBuilder}'s per-resource repetition.
 *
 * <p>Stateless and kind-agnostic, the same discipline {@code PreambleBuilder} itself follows:
 * this class does not decide which snippets belong in the file, only how to lay out whichever
 * ones a caller ({@code SaveCommand}) already chose.
 */
public final class DrlWriter {

    /**
     * The story's own listed file order — "package, imports, globals, declares, functions,
     * queries, rules" — not {@link SnippetKind#values()}'s declaration order, which places
     * {@code FUNCTION} after {@code QUERY} where this file needs it before.
     */
    private static final List<SnippetKind> EXPORT_ORDER = List.of(
            SnippetKind.IMPORT, SnippetKind.GLOBAL, SnippetKind.DECLARE,
            SnippetKind.FUNCTION, SnippetKind.QUERY, SnippetKind.RULE);

    private DrlWriter() {
    }

    /**
     * Assembles {@code snippets} into one standalone DRL file's text. A kind with nothing in
     * {@code snippets} contributes nothing — no empty section header, the same "report what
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
