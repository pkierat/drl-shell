package dev.kierat.drlshell.definitions;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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
 * <p>The failure's <em>message</em> is passed through unchanged, with exactly one exception:
 * an unresolvable import, whose engine wording ({@code Error importing : 'com.acme.Order'})
 * names the symptom and neither the cause nor the remedy. US-06 rewrites that one to say the
 * type cannot be resolved and to point at {@code /classpath add} — which only became an honest
 * thing to say once US-04 shipped that command.
 *
 * <p>{@code column} is passed through unchanged rather than offset: unlike {@code line}, it
 * is intra-line, and the preamble only ever prepends whole lines, so it never shifts a
 * column. It is still only ever present for {@code RuleBase}'s own manufactured C-7
 * diagnostic — verified that {@code Message.getColumn()} is always {@code 0} for an ordinary
 * compile error, which would be inventing a position rather than reporting one (P-10).
 *
 * <p>If the mapped line falls outside the snippet's own text, the diagnostic degrades to no
 * source line and no column rather than inventing either — the same rule the column
 * translation already follows, applied to a second case where a position cannot honestly be
 * claimed. An unresolvable import reaches exactly this path: the engine reports line 1 against
 * a resource whose preamble is one line, so the mapped line is 0 — and a static one reports
 * line {@code -1}. Neither is a position in the user's own text, and neither is rendered as
 * one. The message names the type, which is the information that actually helps.
 */
public final class DiagnosticMapper {

    /** The engine's own wording for an import it could not resolve (US-06, verified). */
    private static final Pattern IMPORT_FAILURE =
            Pattern.compile("^Error importing\\s*:\\s*'([^']+)'\\s*$");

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
        Integer column = located ? failure.column() : null;

        return new Outcome.Diagnostic(snippetId, translate(failure.message()), line, column, sourceLine);
    }

    /**
     * The one message-vocabulary translation this class performs (US-06), sketched in the
     * design and deliberately deferred until {@code /classpath} existed to point at — naming a
     * command that does not exist would be a false statement about it (P-11), which is why this
     * could not land before US-04.
     *
     * <p>The engine says {@code Error importing : 'com.acme.Order'} and stops there. That names
     * the symptom without naming either the cause or the remedy, and the remedy is almost always
     * the same one: the type is not on the session classpath. Everything else the engine reports
     * is passed through untouched — this shell improves the wording of exactly one diagnostic,
     * not the compiler's judgement of any of them (D-6).
     */
    private static String translate(String message) {
        Matcher importFailure = IMPORT_FAILURE.matcher(message);
        if (!importFailure.matches()) {
            return message;
        }
        String name = importFailure.group(1);
        return name + " cannot be resolved. If it is your own class, put it on the session "
                + "classpath first: /classpath add <path>";
    }

    /**
     * The same line-offset arithmetic as {@link #map}, for a failure against a synthetic
     * query resource that is never a real {@link Snippet} — an ad-hoc query (US-24) or a
     * pattern-addressing one (US-19), both of which {@code QueryRunner} builds and removes in
     * one call, D-10. {@link #map} cannot be reused directly: it inverts a failure's path back
     * to a {@code SnippetId} via {@link ResourceNamer#idFor}, which throws for exactly the
     * paths these callers use. {@code snippetId} is therefore always {@code null}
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
        Integer column = located ? failure.column() : null;

        return new Outcome.Diagnostic(null, failure.message(), line, column, sourceLine);
    }

    /**
     * {@link #map}'s own arithmetic, for a failure against a snippet the caller already holds
     * directly rather than one it could look up by the failure's own path — US-11's own shape:
     * a rejected global-invalidation batch fails against a <em>candidate</em> path for a
     * rewritten rule or query, one that (the whole batch having been refused) is never actually
     * installed, so {@link ResourceNamer#idFor}'s own parse of {@code failure.path()} would
     * name an id {@link SnippetStore} never heard of. The caller — {@code Shell.submitGlobal},
     * which built the candidate batch and therefore already knows which <em>currently active</em>
     * snippet each candidate path was standing in for — passes that snippet directly, and its
     * own, real, already-installed id is what the returned {@code Diagnostic} names, not a
     * phantom candidate id nobody could ever look up.
     *
     * @param preambleLineCount the preamble every resource in the invalidation batch shares —
     *     one new {@code rulePreamble()}, identical for every rewritten rule and query
     * @param snippet the currently active snippet whose candidate rewrite this failure was
     *     reported against
     */
    public static Outcome.Diagnostic mapAgainstSnippet(RuleBase.BuildFailure failure, int preambleLineCount,
            Snippet snippet) {
        int line = failure.line() - preambleLineCount;
        List<String> lines = snippet.verbatimSource().lines().toList();
        boolean located = line >= 1 && line <= lines.size();

        String sourceLine = located ? lines.get(line - 1) : "";
        Integer column = located ? failure.column() : null;

        return new Outcome.Diagnostic(snippet.id(), translate(failure.message()), line, column, sourceLine);
    }
}
