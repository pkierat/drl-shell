package dev.kierat.drlshell.definitions;

import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.engine.RuleBase;

/**
 * Turns a {@code RuleBase.BuildFailure} — deliberately raw engine coordinates, by that
 * class's own design — into an {@code Outcome.Diagnostic} located in the text the user
 * actually typed (solution-design.adoc, US-15, P-10).
 *
 * <p>Two translations, both load-bearing:
 *
 * <ul>
 *   <li>The failure's line, minus the preamble's line count for that resource (C-4). The
 *       offset is not a constant — it grows with every active import and global — so callers
 *       pass the count {@link PreambleBuilder} actually reported for the preamble it built
 *       for that resource, never a literal.
 *   <li>The failure's path, back to a {@link SnippetId}, through {@link ResourceNamer#idFor}.
 *       That method already accepts both the full path this shell writes and the shorter
 *       form {@code Message.getPath()} actually reports (verified), so this class does not
 *       need to know which one it was handed.
 * </ul>
 *
 * <p>{@code column} is passed through unchanged rather than offset: unlike {@code line}, it
 * is intra-line, and the preamble only ever prepends whole lines, so it never shifts a
 * column. It is still only ever present for {@code RuleBase}'s own manufactured C-7
 * diagnostic — verified that {@code Message.getColumn()} is always {@code 0} for an ordinary
 * compile error, which would be inventing a position rather than reporting one (P-10). The
 * message-vocabulary translation the design sketches — naming an unresolvable type and
 * pointing at {@code /classpath add} — is deliberately not built yet; {@code /classpath} is
 * out of scope until US-04 (solution-design.adoc Open Question 11 territory, though not
 * itself numbered there).
 *
 * <p>If the mapped line falls outside the snippet's own text, the diagnostic degrades to no
 * source line and no column rather than inventing either — the same rule the column
 * translation already follows, applied to a second case where a position cannot honestly be
 * claimed.
 */
public final class DiagnosticMapper {

    private DiagnosticMapper() {
    }

    /**
     * @param preambleLineCount how many lines precede the user's own text in the resource the
     *     failure was reported against — {@link PreambleBuilder.Preamble#lineCount()} for the
     *     preamble actually used to build that resource.
     * @param verbatimSource the exact text the user typed for that snippet, with no preamble —
     *     what {@code SnippetStore} holds, used only to quote the offending line back.
     */
    public static Outcome.Diagnostic map(RuleBase.BuildFailure failure, int preambleLineCount,
            String verbatimSource) {
        SnippetId snippetId = ResourceNamer.idFor(failure.path())
                .orElseThrow(() -> new IllegalStateException(
                        "engine reported a failure against a path this shell never wrote: "
                                + failure.path()));

        int line = failure.line() - preambleLineCount;
        List<String> lines = verbatimSource.lines().toList();
        boolean located = line >= 1 && line <= lines.size();

        String sourceLine = located ? lines.get(line - 1) : "";
        OptionalInt column = located ? failure.column() : OptionalInt.empty();

        return new Outcome.Diagnostic(Optional.of(snippetId), failure.message(), line, column,
                sourceLine);
    }

    /**
     * The same line-offset arithmetic as {@link #map}, for a failure against a synthetic
     * query resource that is never a real {@link Snippet} — an ad-hoc query (US-24) or a
     * pattern-addressing one (US-19), both of which {@code QueryRunner} builds and removes in
     * one call, D-10. {@link #map} cannot be reused directly: it inverts a failure's path back
     * to a {@code SnippetId} via {@link ResourceNamer#idFor}, which throws for exactly the
     * paths these callers use. {@code snippetId} is therefore always {@link Optional#empty()}
     * here, and the offset carries one extra line — the synthetic {@code query "$name$n"()}
     * header {@code QueryRunner} prepends after the preamble, which the user never typed.
     *
     * @param preambleLineCount the preamble actually used to build the synthetic resource
     * @param userText the exact pattern text the user typed, with no preamble and no
     *     synthetic query header — used only to quote the offending line back
     */
    public static Outcome.Diagnostic mapSyntheticQuery(RuleBase.BuildFailure failure, int preambleLineCount,
            String userText) {
        int offset = preambleLineCount + 1;
        int line = failure.line() - offset;
        List<String> lines = userText.lines().toList();
        boolean located = line >= 1 && line <= lines.size();

        String sourceLine = located ? lines.get(line - 1) : "";
        OptionalInt column = located ? failure.column() : OptionalInt.empty();

        return new Outcome.Diagnostic(Optional.empty(), failure.message(), line, column, sourceLine);
    }
}
