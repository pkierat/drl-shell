package dev.kierat.drlshell.definitions;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.jspecify.annotations.Nullable;

import dev.kierat.drlshell.InputClassifier;
import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.WordBoundaryMatcher;
import dev.kierat.drlshell.engine.ResourceNamer;
import dev.kierat.drlshell.engine.RuleBase;
import dev.kierat.drlshell.engine.SnippetId;

/**
 * Turns a {@code RuleBase.BuildFailure} - deliberately raw engine coordinates, by that
 * class's own design - into an {@code Outcome.Diagnostic} located in the text the user
 * actually typed.
 *
 * <p><b>{@code ResourceNamer.idFor} no longer runs here</b> (M16's own {@code T-7}): {@code
 * BuildFailure} now names its own snippet, resolved once by {@code RuleBase} itself at
 * construction, in the one place that still needs {@link ResourceNamer} for that purpose. This
 * class only reads {@link RuleBase.BuildFailure#snippetId()} - the one invariant it still
 * enforces is that a non-empty path names a real snippet, since an engine-reported failure
 * against a path this shell never wrote is still a bug worth an exception, not a silent
 * unlocated diagnostic. {@link ResourceNamer#PACKAGE} is the one thing still imported here,
 * for {@link #SNIPPET_PATH_IN_BRACKETS} - scrubbing this shell's own injected path out of a
 * message's text is a different concern from identifying a snippet, and stays here.
 *
 * <p><b>The preamble-line-count offset stays a caller-supplied argument</b>, not yet "the
 * adapter's own business" the way {@code T-7}'s own text also asks for: unifying it with {@code
 * BuildFailure} construction would need {@code RuleBase} to track a preamble line count per
 * resource, real snippets and {@code QueryRunner}'s synthetic, never-installed ones alike, under
 * two different offset formulas ({@link #map} versus {@link #mapSyntheticQuery}) that do not
 * unify cleanly. Deferred rather than forced, since nothing here is untested today - {@code
 * DiagnosticMapperTest} and {@code CompileMessageShapeContractTest} between them pin nineteen-plus
 * cases of exactly this arithmetic, and the snippet-naming half above is the change with the
 * clear win.
 *
 * <p>Two translations, both load-bearing:
 *
 * <ul>
 *   <li>The failure's line, minus the preamble's line count for that resource. The offset is
 *       not a constant - it grows with every active import and global - so callers pass the
 *       count {@link PreambleBuilder} actually reported for the preamble it built for that
 *       resource, never a literal.
 *   <li>The failure's snippet, already named by {@link RuleBase.BuildFailure#snippetId()} -
 *       nothing here inverts a path to get it any more.
 * </ul>
 *
 * <p>The failure's <em>message</em> is passed through unchanged, with exactly one exception:
 * an unresolvable import, whose engine wording ({@code Error importing : 'com.acme.Order'})
 * names the symptom and neither the cause nor the remedy. That one is rewritten to say the
 * type cannot be resolved and to point at {@code /classpath add}.
 *
 * <p>{@code column} is passed through unchanged rather than offset: unlike {@code line}, it
 * is intra-line, and the preamble only ever prepends whole lines, so it never shifts a
 * column. {@code Message.getColumn()} is always {@code 0} for an ordinary compile error, so
 * where the engine reports no column this class <em>locates</em> one instead (US-53) - see
 * {@link #locateColumn}. A column the engine or {@code RuleBase} did report always wins:
 * {@code checkExtendsClause} knows its position because its own regex matched it, and an
 * inferred position must never displace a known one.
 *
 * <p>If the mapped line falls outside the snippet's own text, the diagnostic degrades to no
 * source line and no column rather than inventing either - the same rule the column
 * translation already follows, applied to a second case where a position cannot honestly be
 * claimed. An unresolvable import reaches exactly this path: the engine reports line 1 against
 * a resource whose preamble is one line, so the mapped line is 0 - and a static one reports
 * line {@code -1}. Neither is a position in the user's own text, and neither is rendered as
 * one. The message names the type, which is the information that actually helps.
 */
public final class DiagnosticMapper {

    /** The engine's own wording for an import it could not resolve. */
    private static final Pattern IMPORT_FAILURE =
            Pattern.compile("^Error importing\\s*:\\s*'([^']+)'\\s*$");

    /** {@code US-53}: every single-quoted run in an engine message is a candidate identifier. */
    private static final Pattern QUOTED_IDENTIFIER = Pattern.compile("'([^']*)'");

    /** {@code  in shell/snippet-3.drl]} - the tail of the engine's own {@code [Rule "x" in <path>]} form. */
    private static final Pattern SNIPPET_PATH_IN_BRACKETS = Pattern.compile(
            "\\s+in\\s+(?:src/main/resources/)?" + ResourceNamer.PACKAGE + "/[^\\s\\]]+\\.drl\\]");

    private DiagnosticMapper() {
    }

    /**
     * @param preambleLineCount how many lines precede the user's own text in the resource the
     *     failure was reported against - {@link PreambleBuilder.Preamble#lineCount()} for the
     *     preamble actually used to build that resource.
     * @param verbatimSource the exact text the user typed for that snippet, with no preamble -
     *     what {@code SnippetStore} holds, used only to quote the offending line back.
     */
    public static Outcome.Diagnostic map(RuleBase.BuildFailure failure, int preambleLineCount,
            String verbatimSource) {
        if (failure.path().isEmpty()) {
            // The candidate build itself threw, blaming no one resource, so there is no path
            // to map. A genuine, anticipated failure mode, not the "engine reported a failure
            // against a path this shell never wrote" invariant the throw below still guards.
            // Degrades to an unlocated diagnostic, the same "no source line, no column" rule
            // this method applies when a mapped line falls outside the snippet's own text.
            return new Outcome.Diagnostic(null, translate(failure.message()), 0, null, "");
        }
        if (failure.snippetId() == null) {
            throw new IllegalStateException(
                    "engine reported a failure against a path this shell never wrote: " + failure.path());
        }
        SnippetId snippetId = new SnippetId(failure.snippetId());

        int line = failure.line() - preambleLineCount;
        List<String> lines = verbatimSource.lines().toList();
        boolean located = line >= 1 && line <= lines.size();

        String sourceLine = located ? lines.get(line - 1) : "";
        Integer column = column(failure, sourceLine);

        return new Outcome.Diagnostic(snippetId, translate(failure.message()), line, column, sourceLine);
    }

    /**
     * The column to report: whatever the failure already carries - {@code RuleBase}'s
     * extends-clause pre-check knows its position, because its own regex matched it - and
     * otherwise one located in the author's line. An inferred position never displaces a known
     * one, and neither is ever claimed for a line that could not be located at all.
     */
    private static @Nullable Integer column(RuleBase.BuildFailure failure, String sourceLine) {
        if (sourceLine.isEmpty()) {
            return null;
        }
        return failure.column() != null ? failure.column() : locateColumn(failure.message(), sourceLine);
    }

    /**
     * The column of the token the engine objected to, located in the author's own source line -
     * or {@code null} wherever it cannot be found unambiguously, which is most shapes.
     *
     * <p><b>The engine gives no column for an ordinary compile error</b> ({@code Message
     * .getColumn()} is measured {@code 0} for every shape - see
     * {@code CompileMessageShapeContractTest}), so the position is recovered from the message's
     * own quoted identifier instead. That is an inference, not a reading, and everything here
     * exists to keep it from becoming a guess:
     *
     * <ul>
     *   <li><b>Every</b> single-quoted run is a candidate, not the first one. A message
     *       routinely quotes the rule it was building as well as the name it objected to, so
     *       "take {@code group(1)}" would point at a rule name.
     *   <li>A candidate survives only if it occurs <em>exactly once</em> in the line, and a
     *       column is produced only if <em>exactly one</em> candidate survives. None, several,
     *       or a token appearing twice is reported as absence: a caret under the wrong
     *       occurrence is actionable-looking and wrong, which is the failure mode {@code P-10}
     *       exists to prevent.
     *   <li>The scan runs over {@code InputClassifier}'s masked view, never the raw line. An
     *       identifier that also appears in a comment or a string literal on that line defeats
     *       an unmasked scan in both directions - the extra occurrence either suppresses a
     *       caret that was available, or draws one under text the compiler never read. Masking
     *       replaces content one character at a time, so an index into the masked line is an
     *       index into the real one.
     *   <li>Whole-word matching only, so a punctuation token - the syntax-error shape quotes
     *       {@code ')'} - matches nothing and yields no caret rather than a caret somewhere
     *       arbitrary.
     *   <li>No caret at all for a line containing a tab: a column is a character index, the
     *       renderer's gutter is fixed, and the width a tab occupies is the terminal's business
     *       rather than this shell's. Expanding tabs to an assumed width would produce a caret
     *       that is confidently misplaced instead of honestly absent.
     * </ul>
     *
     * @return a 1-based column into {@code sourceLine}, or {@code null}
     */
    private static @Nullable Integer locateColumn(String message, String sourceLine) {
        if (sourceLine.isEmpty() || sourceLine.indexOf('\t') >= 0) {
            return null;
        }
        String masked = InputClassifier.maskStringsCommentsAndTextBlocks(sourceLine);

        Integer found = null;
        for (String candidate : QUOTED_IDENTIFIER.matcher(message).results()
                .map(result -> result.group(1))
                .distinct()
                .toList()) {
            if (candidate.isEmpty() || !Character.isJavaIdentifierPart(candidate.charAt(0))) {
                continue;
            }
            Matcher occurrences = WordBoundaryMatcher.wholeWordPattern(candidate).matcher(masked);
            if (!occurrences.find()) {
                continue;
            }
            int start = occurrences.start();
            if (occurrences.find()) {
                // Twice in the line: this candidate is unusable, and so is the whole diagnostic -
                // the third scenario's "no caret, rather than one under a guess".
                return null;
            }
            if (found != null) {
                // Two different candidates each occur once: nothing here can say which one the
                // engine meant.
                return null;
            }
            found = start + 1;
        }
        return found;
    }

    /**
     * The one message-vocabulary translation this class performs.
     *
     * <p>The engine says {@code Error importing : 'com.acme.Order'} and stops there. That names
     * the symptom without naming either the cause or the remedy, and the remedy is almost always
     * the same one: the type is not on the session classpath. Everything else the engine reports
     * is passed through untouched - this shell improves the wording of exactly one diagnostic,
     * not the compiler's judgement of any of them.
     */
    private static String translate(String message) {
        String withoutOurOwnPath = withoutResourcePath(message);
        Matcher importFailure = IMPORT_FAILURE.matcher(withoutOurOwnPath);
        if (!importFailure.matches()) {
            return withoutOurOwnPath;
        }
        String name = importFailure.group(1);
        return name + " cannot be resolved. If it is your own class, put it on the session "
                + "classpath first: /classpath add <path>";
    }

    /**
     * The one other thing removed from a message - and it is removal, not translation: the
     * in-memory resource path this shell wrote for a snippet.
     *
     * <p>A runtime evaluation failure names both the rule and the file, as in {@code Error
     * evaluating constraint 'boom(age) > 0' in [Rule "adult" in shell/snippet-3.drl]}. The rule
     * name is the author's own and stays. The path is one this shell invented: it appears in no
     * text the author ever typed, and they cannot open, look at or act on it.
     *
     * <p>The boundary is the same one every scrub here follows - what this shell injected comes
     * out, and the compiler's own judgement is untouched.
     */
    private static String withoutResourcePath(String message) {
        return SNIPPET_PATH_IN_BRACKETS.matcher(message).replaceAll("]");
    }

    /**
     * The same line-offset arithmetic as {@link #map}, for a failure against a synthetic
     * query resource that is never a real {@link Snippet} - an ad-hoc query or a
     * pattern-addressing one, both of which {@code QueryRunner} builds and removes in one call.
     * {@link #map} cannot be reused directly: a synthetic path never matches {@link
     * ResourceNamer}'s own convention, so {@code RuleBase} itself never resolves one to a
     * snippet id, and {@link #map} throws for exactly the failures these callers produce.
     * {@code snippetId} is therefore always {@code null} here, and the
     * offset carries one extra line - the synthetic {@code query "$name$n"()} header
     * {@code QueryRunner} prepends after the preamble, which the user never typed.
     *
     * @param preambleLineCount the preamble actually used to build the synthetic resource
     * @param userText the exact pattern text the user typed, with no preamble and no
     *     synthetic query header - used only to quote the offending line back
     */
    public static Outcome.Diagnostic mapSyntheticQuery(RuleBase.BuildFailure failure, int preambleLineCount,
            String userText) {
        int offset = preambleLineCount + 1;
        int line = failure.line() - offset;
        List<String> lines = userText.lines().toList();
        boolean located = line >= 1 && line <= lines.size();

        String sourceLine = located ? lines.get(line - 1) : "";
        Integer column = column(failure, sourceLine);

        return new Outcome.Diagnostic(null, failure.message(), line, column, sourceLine);
    }

    /**
     * {@link #map}'s own arithmetic, for a failure against a snippet the caller already holds
     * directly rather than one it could look up from {@code failure.snippetId()}: a rejected
     * global-invalidation batch fails against a <em>candidate</em> path for a rewritten rule or
     * query, one that (the whole batch having been refused) is never actually installed - {@code
     * RuleBase} resolves that candidate path to a real id regardless (it follows {@link
     * ResourceNamer}'s own naming convention same as any other), but it is one {@link
     * SnippetStore} never heard of. The caller - {@code Shell.submitGlobal}, which built
     * the candidate batch and therefore already knows which <em>currently active</em> snippet
     * each candidate path was standing in for - passes that snippet directly, and its own,
     * real, already-installed id is what the returned {@code Diagnostic} names, not a phantom
     * candidate id nobody could ever look up.
     *
     * @param preambleLineCount the preamble every resource in the invalidation batch shares -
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
        Integer column = column(failure, sourceLine);

        return new Outcome.Diagnostic(snippet.id(), translate(failure.message()), line, column, sourceLine);
    }
}
