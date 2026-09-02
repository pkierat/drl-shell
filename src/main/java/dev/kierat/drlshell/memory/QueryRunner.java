package dev.kierat.drlshell.memory;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

import org.drools.drl.ast.descr.AndDescr;
import org.drools.drl.ast.descr.BaseDescr;
import org.drools.drl.ast.descr.ConditionalElementDescr;
import org.drools.drl.ast.descr.ExistsDescr;
import org.drools.drl.ast.descr.ForallDescr;
import org.drools.drl.ast.descr.NotDescr;
import org.drools.drl.ast.descr.PackageDescr;
import org.drools.drl.ast.descr.PatternDescr;
import org.drools.drl.ast.descr.RuleDescr;
import org.drools.drl.parser.DrlParser;
import org.drools.drl.parser.DroolsParserException;
import org.kie.api.runtime.rule.QueryResults;
import org.kie.api.runtime.rule.QueryResultsRow;
import org.kie.api.runtime.rule.Variable;

import dev.kierat.drlshell.definitions.PreambleBuilder;
import dev.kierat.drlshell.definitions.QuerySignature;
import dev.kierat.drlshell.definitions.ResourceNamer;
import dev.kierat.drlshell.definitions.Snippet;
import dev.kierat.drlshell.engine.RuleBase;

/**
 * {@code /query <patterns>}: an ad-hoc query becomes {@code query "$adhoc$<n>"() <patterns>
 * end}, added incrementally, run once, and removed - always, whether running it succeeds or
 * not. Never a {@code Snippet}: never visible to {@code /list}, {@code /rules} or
 * {@code /save}.
 *
 * <p>Two engine findings shape it:
 *
 * <ul>
 * <li><b>A fact inserted but never fired over is matched twice</b> by the first query later
 * added for it ({@code C-10}) - and, worse, that query resource can then never be removed again
 * ({@code C-23}), which is what a transient query below is always about to do. Neither is this
 * class's own concern any more: {@code RuleBase.flushPropagation} runs before every install,
 * unconditionally, so {@link RuleBase#add} below is already safe by the time it is reached. It
 * used to be, via a {@code Runnable} every caller had to remember to thread through - removed
 * by the post-M10 review's own {@code U1}, which found the guard it carried was gated, and
 * silently skipped in exactly the sessions that needed it.
 * <li><b>{@code QueryResults.getIdentifiers()}'s order is not declaration order.</b> It
 * tracks the identifier names themselves (consistent with an unordered, hash-keyed
 * collection internally), not their position in the pattern text. Column order is instead
 * derived by this class's own {@code drools-drl-parser} scan of the pattern text - the same
 * scan that finds each unbound pattern for implicit binding - never from
 * {@code getIdentifiers()}, which is used only as a graceful fallback if that scan itself
 * could not parse the text (in which case {@code RuleBase.add}'s own compiler error is what
 * actually gets reported to the user; this class never invents a diagnostic the real compiler
 * did not raise).
 * <li><b>A binding inside {@code not}/{@code exists} compiles but cannot be read back.</b>
 * {@code not $x : Order(...)} (or {@code exists}) installs cleanly, {@code $x} is silently
 * absent from {@code getIdentifiers()}, and {@code QueryResultsRow.get("$x")} throws
 * {@code IllegalArgumentException}. Not a defect to work around - {@code not} succeeds
 * exactly when no such fact exists and {@code exists} does not isolate one, so there is
 * genuinely nothing for a row to carry there. {@link #collectReadablePatterns} therefore
 * never descends into a {@code NotDescr}/{@code ExistsDescr}/{@code ForallDescr} at all: no
 * pattern inside one becomes a column, bound or not, explicit or synthetic - the shell binds
 * each pattern's fact implicitly everywhere else, and it narrows there because the engine
 * leaves nothing to bind, not because the scan cannot reach that far.
 * </ul>
 *
 * <p>Implicit binding reaches a top-level or {@code and}/{@code or}-nested base pattern with
 * no {@code $x :} prefix, rewriting it with a synthetic {@code $row$<n> :} binding inserted at
 * the exact offset {@code drools-drl-parser} reports for that pattern. Two further, accepted
 * boundaries, both documented on {@link #collectReadablePatterns} rather than chased further:
 * an unbound pattern inside a multi-branch {@code or} draws its own, independently-numbered
 * synthetic binding per branch, since this class does not unify synthetic names across
 * branches - a row satisfying only one branch then has nothing for the other branch's column,
 * reported as {@code null} by {@link #readCell} rather than thrown; and a pattern that is
 * itself the source of a {@code from}/{@code accumulate} clause (nested inside {@code
 * PatternDescr#getSource()}) is not reached by this walk at all - reachable only through the
 * outer pattern's own binding, which every meaningful {@code from}/{@code accumulate} usage
 * already supplies.
 */
public final class QueryRunner {

    private static final AtomicInteger SEQUENCE = new AtomicInteger();
    // R11 (post-M7 code review): reads ResourceNamer's own copy rather than holding a second
    // one - the memory/engine layering RuleBase's own class Javadoc protects does not reach
    // definitions, so this class taking the dependency is not a layering violation.
    private static final String PACKAGE = ResourceNamer.PACKAGE;

    private QueryRunner() {
    }

    /**
     * @param preamble the same preamble policy {@code Shell} applies to a rule resource
     * @param patterns the user's own, unparsed LHS text
     */
    public static QueryOutcome run(RuleBase ruleBase,
            PreambleBuilder.Preamble preamble, String patterns) {
        Rewrite rewrite = rewrite(patterns);
        int n = SEQUENCE.incrementAndGet();
        String queryName = "$adhoc$" + n;
        String path = ResourceNamer.syntheticPath("adhoc-%d.drl".formatted(n));
        String content = "%squery \"%s\"()%n%s%nend%n".formatted(preamble.text(), queryName, rewrite.lhsText());

        RuleBase.BuildResult result = ruleBase.add(path, content);
        if (result instanceof RuleBase.BuildResult.Rejected(var failures)) {
            return new QueryOutcome.Rejected(
                    withoutScaffolding(failures, queryName, null, null), preamble.lineCount());
        }
        try {
            QueryResults results = ruleBase.session().getQueryResults(queryName);
            List<String> columns = rewrite.parsed() ? rewrite.columns() : List.of(results.getIdentifiers());
            List<Map<String, Object>> rows = new ArrayList<>();
            for (QueryResultsRow row : results) {
                Map<String, Object> values = new LinkedHashMap<>();
                for (String column : columns) {
                    values.put(column, readCell(row, column));
                }
                rows.add(values);
            }
            return new QueryOutcome.Matched(columns, rows);
        } catch (RuntimeException | StackOverflowError e) {
            // post-M13 review X2. The patterns compiled; evaluating them against live facts is
            // what threw - a constraint calling a function that divides by zero, say. Its two
            // sibling paths in this same class ({@link #runNamed}, {@link #evaluate}) have
            // always caught exactly this; the ad-hoc path and {@link #matchFacts} did not, so
            // it reached Shell.execute's own backstop and the author was told their pattern was
            // a bug in the shell. Reported as a rejection of the pattern they typed instead,
            // unlocated (there is no line to blame - nothing failed to compile).
            return new QueryOutcome.Rejected(
                    List.of(evaluationFailure(e, queryName, path)), preamble.lineCount());
        } finally {
            // Removed always, including when reading the results somehow fails above - the
            // synthetic resource must never outlive this one call. That promise held only
            // because RuleBase.flushPropagation stopped throwing (X2): this removal reaches it,
            // and a throw there left the synthetic resource in the rule base for good.
            ruleBase.remove(path);
        }
    }

    /**
     * {@code /query <name>(<args>)}: runs an already-defined named query directly through
     * {@code session.getQueryResults(name, args...)} - no transient resource, nothing written
     * to the {@code KieFileSystem}, unlike {@link #run}'s ad-hoc path: the query already
     * exists, so there is nothing to add and nothing to remove.
     *
     * <p><b>Column selection:</b> every declared parameter invoked as an output hole
     * ({@code ?out} or {@code _}), in declared order, followed by every identifier the query's
     * own LHS binds - found by parsing the snippet's own {@code verbatimSource} the same
     * structural way {@link #rewrite} already parses ad-hoc pattern text, reusing {@link
     * #collectReadablePatterns}'s existing walk. Never from {@code QueryResults
     * .getIdentifiers()}, whose order is not declaration order. A <em>bound</em> (non-hole)
     * parameter is deliberately excluded even though it remains a real, readable identifier -
     * one column per bound declaration is the intent.
     *
     * <p>Three ways this can be rejected before or during the call, each a shell-level {@link
     * NamedQueryOutcome.Rejected} rather than an uncaught exception: wrong arity (checked up
     * front, before evaluating anything - cheaper and more informative than the engine's own
     * "wrong number of arguments" message, which names neither the parameter names nor their
     * types); an argument expression that fails to evaluate; and a wrong-typed argument, caught
     * only when {@code getQueryResults} itself throws ({@code
     * org.drools.mvel.ConstraintEvaluationException}, naming an internal resource path a user
     * never wrote) - deliberately not pre-validated against the declared parameter types, since
     * the engine's own evaluation is what MVEL's value already has to agree with regardless.
     *
     * @param factCodec evaluates each non-hole argument expression - never used to construct or
     *         read a fact here, only a bare value
     * @param rawArguments the user's own, unparsed argument-list text - {@code null} or blank
     *         for a bare {@code name} or {@code name()} invocation
     */
    public static NamedQueryOutcome runNamed(RuleBase ruleBase, Snippet.Query querySnippet,
            FactCodec factCodec, String rawArguments) {
        Optional<QuerySignature> parsedSignature = QuerySignature.parse(querySnippet.verbatimSource());
        if (parsedSignature.isEmpty()) {
            // Never reached in practice - this snippet already compiled - but a failure here
            // is still reported rather than assumed impossible.
            return new NamedQueryOutcome.Rejected(
                    "cannot read query \"" + querySnippet.definedName() + "\"'s own signature");
        }
        QuerySignature signature = parsedSignature.get();
        List<String> argumentTexts = FactCodec.splitTopLevel(rawArguments == null ? "" : rawArguments, ',');

        if (argumentTexts.size() != signature.parameters().size()) {
            return new NamedQueryOutcome.Rejected(
                    "query \"%s\" expects %d argument(s): %s - got %d".formatted(signature.definedName(), signature.parameters().size(),
                            signature.parameterListText(), argumentTexts.size()));
        }

        List<Boolean> holes = new ArrayList<>();
        Object[] arguments = new Object[argumentTexts.size()];
        for (int i = 0; i < argumentTexts.size(); i++) {
            String text = argumentTexts.get(i).strip();
            boolean hole = text.equals("?out") || text.equals("_");
            holes.add(hole);
            if (hole) {
                arguments[i] = Variable.v;
                continue;
            }
            try {
                arguments[i] = factCodec.evaluateExpression(text);
            } catch (RuntimeException e) {
                return new NamedQueryOutcome.Rejected("query \"%s\" %s: argument %d ('%s') %s"
                                .formatted(signature.definedName(), signature.parameterListText(), i + 1, text, e.getMessage()));
            }
        }

        List<String> columns = namedQueryColumns(signature, holes, querySnippet.verbatimSource());

        QueryResults results;
        try {
            results = ruleBase.session().getQueryResults(signature.definedName(), arguments);
        } catch (RuntimeException e) {
            return new NamedQueryOutcome.Rejected("query \"%s\" %s: %s".formatted(signature.definedName(), signature.parameterListText(), e.getMessage()));
        }

        List<Map<String, Object>> rows = new ArrayList<>();
        for (QueryResultsRow row : results) {
            Map<String, Object> values = new LinkedHashMap<>();
            for (String column : columns) {
                values.put(column, readCell(row, column));
            }
            rows.add(values);
        }
        return new NamedQueryOutcome.Matched(columns, rows);
    }

    /** Declared parameters invoked as an output hole, in declared order, then every LHS-bound identifier. */
    private static List<String> namedQueryColumns(QuerySignature signature, List<Boolean> holes,
            String verbatimSource) {
        List<String> columns = new ArrayList<>();
        for (int i = 0; i < signature.parameters().size(); i++) {
            if (Boolean.TRUE.equals(holes.get(i))) {
                columns.add(signature.parameters().get(i).name());
            }
        }
        for (String identifier : lhsBoundIdentifiers(verbatimSource)) {
            boolean isParameter = signature.parameters().stream().anyMatch(p -> p.name().equals(identifier));
            if (!isParameter && !columns.contains(identifier)) {
                columns.add(identifier);
            }
        }
        return columns;
    }

    /**
     * Every identifier the query's own LHS binds, in text order, deduplicated - a purely
     * structural parse, the package line alone, never the real preamble: this asks only "what
     * does this text bind", not "does it compile against the live session", the same scope
     * {@link #rewrite}'s own probe already keeps. {@code List.of()} if the probe itself cannot
     * parse (never reached in practice - {@code verbatimSource} already compiled as part of the
     * live rule base - but the real diagnostic then comes from nowhere here, which is safer
     * than inventing one).
     */
    private static List<String> lhsBoundIdentifiers(String verbatimSource) {
        DrlParser parser = new DrlParser();
        PackageDescr parsed;
        try {
            parsed = parser.parse(false, "package %s;%n%s".formatted(PACKAGE, verbatimSource));
        } catch (DroolsParserException | RuntimeException e) {
            return List.of();
        }
        if (!parser.getErrors().isEmpty() || parsed.getRules().isEmpty()) {
            return List.of();
        }
        AndDescr lhs = parsed.getRules().getFirst().getLhs();
        if (lhs == null) {
            return List.of();
        }

        List<PatternDescr> patterns = new ArrayList<>();
        collectReadablePatterns(lhs, patterns);

        List<String> identifiers = new ArrayList<>();
        for (PatternDescr pattern : patterns) {
            for (String bound : pattern.getAllBoundIdentifiers()) {
                if (!identifiers.contains(bound)) {
                    identifiers.add(bound);
                }
            }
        }
        return identifiers;
    }

    /**
     * A single row's value for {@code column}, or {@code null} if this particular row has
     * nothing bound to it - the case for an {@code or}'s own branch that did not match: every
     * branch's pattern is a column (this class does not unify synthetic or explicit bindings
     * across branches beyond the one dedup {@link #rewrite} already performs), but a row
     * satisfying only one branch has nothing to bind for the other, and {@link
     * QueryResultsRow#get} throws {@code IllegalArgumentException} for exactly that identifier
     * on exactly that row - not every row, only the ones whose satisfying branch does not carry
     * that column - never for a genuinely unknown column name, which {@code columns} could not
     * contain in the first place. Reported
     * as {@code null} rather than propagated: {@code FactCodec.renderValue(null)} already
     * renders that as the literal {@code "null"}, the same notation an ordinary unset field
     * uses, so an {@code or} branch that did not fire reads exactly like an absent value, not a
     * crash.
     */
    private static Object readCell(QueryResultsRow row, String column) {
        try {
            return row.get(column);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * {@code /eval <expression>}: evaluates {@code expression} once, in the session's type
     * context, through the identical transient-query mechanism {@link #run} already uses - not
     * MVEL, which cannot reach a DRL function at all (no loadable class exists for one, even
     * though {@code KiePackage.getFunctionNames()} reports it).
     *
     * <p>Wrapped in {@code java.util.Collections.singletonList((Object) (...))} rather than a
     * bare {@code from (...)} - a bare {@code from} flattens a returned collection into one row
     * per element (in reverse order) and rejects a {@code void}-returning call outright at
     * build time. The wrapper closes both: a collection becomes one row holding the list
     * itself, and a {@code void} call compiles, runs its side effect, and reports no value -
     * indistinguishable from a genuine {@code null} result, which is `/eval`'s one stated
     * limitation.
     *
     * <p>No preamble beyond the package line: an expression is evaluated in the session's
     * <em>type</em> context (declared types, functions), never against a particular global.
     *
     * <p><b>A rejection's own message has the wrapper scrubbed out of it before it leaves this
     * method (post-M12 review {@code W2}).</b> The wrapper is text <em>this shell</em> injected;
     * the author typed {@code nosuchthing} and was told about
     * {@code java.util.Collections.singletonList((Object) (nosuchthing))} and
     * {@code java.lang.Object.nosuchthing()}. That is the same class of leak {@code US-11b}
     * closed for {@code /delete}, and the ad-hoc {@code /query} path one method away already
     * gets right. Only the scaffolding is removed - the compiler's own judgement, and its own
     * line and column, are passed through exactly as {@code D-6} and {@code DiagnosticMapper}'s
     * own "messages pass through unchanged" discipline require.
     */
    public static EvalOutcome evaluate(RuleBase ruleBase, String expression) {
        int n = SEQUENCE.incrementAndGet();
        String queryName = "$eval$" + n;
        String path = ResourceNamer.syntheticPath("eval-" + n + ".drl");
        String wrapped = evalWrapper(expression);
        String content = "package %s;%nquery \"%s\"()%n    $result : Object() from %s%nend%n"
                .formatted(PACKAGE, queryName, wrapped);

        RuleBase.BuildResult result = ruleBase.add(path, content);
        if (result instanceof RuleBase.BuildResult.Rejected(var failures)) {
            return new EvalOutcome.Rejected(
                    withoutScaffolding(failures, queryName, wrapped, expression.strip()), 1);
        }
        try {
            QueryResults results = ruleBase.session().getQueryResults(queryName);
            var rows = results.iterator();
            Object value = rows.hasNext() ? rows.next().get("$result") : null;
            return new EvalOutcome.Evaluated(value);
        } catch (RuntimeException | StackOverflowError e) {
            // A function that throws at runtime surfaces here, not as a build failure - the
            // expression itself compiled fine, but a real function body can throw just as a
            // rule's consequence can.
            //
            // post-M13 review X5: W2 scrubbed the wrapper out of this method's OTHER exit only.
            // A runtime failure still quoted it back - "[Near : {... java.util.Collections
            // .singletonList((Object) (boom(1))) ....}]", and "In Rule \"$eval$1\"" underneath -
            // so the fix W2 made for a rejection had to be made a second time, here, for a
            // failure. Both exits scrub now, and both leave the compiler's own wording alone.
            String message = e instanceof StackOverflowError
                    ? "evaluating this expression overflowed the stack - check for a function "
                            + "that calls itself without a base case"
                    : withoutScaffolding(e.getMessage(), queryName, wrapped, expression.strip());
            return new EvalOutcome.Failed(message);
        } finally {
            // Removed always, including when reading the result somehow fails above - the
            // synthetic resource must never outlive this one call.
            ruleBase.remove(path);
        }
    }

    /** {@code /eval}'s own {@code D-10} scaffolding around the author's expression - built once, scrubbed once. */
    private static String evalWrapper(String expression) {
        return "java.util.Collections.singletonList((Object) (%s))".formatted(expression);
    }

    /**
     * A runtime evaluation failure, as a {@link RuleBase.BuildFailure} the existing rejection
     * plumbing can carry (post-M13 review {@code X2}).
     *
     * <p>Line {@code 0} on purpose: nothing failed to <em>compile</em>, so there is no line in
     * the author's own text to point at, and {@code DiagnosticMapper.mapSyntheticQuery} already
     * degrades an out-of-range line to an unlocated diagnostic rather than inventing a
     * position - the same rule it applies to an unresolvable import. The message is the
     * engine's own, minus this class's own synthetic query name and resource path.
     */
    private static RuleBase.BuildFailure evaluationFailure(Throwable thrown, String queryName, String path) {
        String message = thrown instanceof StackOverflowError
                ? "evaluating this pattern overflowed the stack - check for a function that "
                        + "calls itself without a base case"
                : withoutScaffolding(thrown.getMessage(), queryName, null, null);
        return new RuleBase.BuildFailure(message == null ? thrown.getClass().getSimpleName() : message, path, 0, null);
    }

    /**
     * {@code failures}, each message put through {@link #withoutScaffolding} (post-M12 review
     * {@code W2}, widened by the post-M13 review's {@code X5}).
     *
     * <p>Every failure reaching a caller of this class was produced while building or
     * evaluating a resource <em>this class</em> named and wrote, so every one of them can name
     * scaffolding the author never typed - originally only {@link #evaluate}'s own wrapper, and
     * as it turned out the synthetic query name and resource path as well.
     */
    private static List<RuleBase.BuildFailure> withoutScaffolding(List<RuleBase.BuildFailure> failures,
            String queryName, String wrapped, String expression) {
        return failures.stream()
                .map(failure -> new RuleBase.BuildFailure(
                        withoutScaffolding(failure.message(), queryName, wrapped, expression),
                        failure.path(), failure.line(), failure.column()))
                .toList();
    }

    /**
     * {@code message} with every trace of this class's own scaffolding removed (post-M12 review
     * {@code W2}, widened by the post-M13 review's {@code X5}): the synthetic query name and
     * resource path every method here builds and discards, and - for {@link #evaluate} - the
     * {@code singletonList((Object) (...))} wrapper it puts around the author's expression.
     *
     * <p>The boundary is the one {@code W2} drew and {@code D-6} requires: text <em>this shell
     * injected</em> comes out, the compiler's own wording, line and column stay exactly as they
     * were. An author who typed {@code /eval boom(1)} is told {@code boom(1): / by zero}, not
     * about a rule named {@code $eval$1} in a file they never wrote.
     *
     * @param wrapped {@link #evalWrapper}'s own text, or {@code null} when the caller wrapped nothing
     * @param expression the author's own expression, paired with {@code wrapped}
     */
    private static String withoutScaffolding(String message, String queryName,
            String wrapped, String expression) {
        if (message == null) {
            return null;
        }
        String cleaned = message;
        if (wrapped != null) {
            cleaned = cleaned.replace(wrapped, expression).replace(evalWrapper(expression), expression);
            if (!cleaned.equals(message)) {
                // The engine draws a caret under the character it means, counted along a line
                // this method has just shortened. Shifting it would be guessing; leaving it
                // would point at the wrong character. It is dropped instead - the same "degrade
                // rather than claim a position that cannot honestly be claimed" rule
                // DiagnosticMapper already applies to a line outside the snippet's own text.
                cleaned = cleaned.replaceAll("(?m)^[ \\t]*\\^[ \\t]*$\\R?", "");
            }
        }
        String quotedName = Pattern.quote(queryName);
        return cleaned
                .replaceAll("\\s*in \\[Rule \"" + quotedName + "\"[^\\]]*\\]", "")
                .replaceAll("(?m)^\\s*In Rule \"" + quotedName + "\"\\s*$", "")
                .replaceAll("\\s*\\[Rule \"" + quotedName + "\"[^\\]]*\\]", "")
                .stripTrailing();
    }

    /** What one {@link #evaluate} call produced - mapped to an {@code Outcome} by {@code EvalCommand}. */
    public sealed interface EvalOutcome {

        /**
         * {@code value} is the expression's own boxed result, or {@code null} for both a
         * genuinely {@code null}-returning expression and a {@code void} one - the one
         * distinction `/eval` cannot recover (see {@link #evaluate}'s own Javadoc).
         */
        record Evaluated(Object value) implements EvalOutcome {
        }

        /** Mirrors {@link RuleBase.BuildResult.Rejected}; {@code preambleLineCount} is the preamble's line-count offset. */
        record Rejected(List<RuleBase.BuildFailure> failures, int preambleLineCount) implements EvalOutcome {
        }

        /**
         * The expression compiled but threw at runtime - a function it called failed, say.
         * Distinct from {@link Rejected}: there is no {@code RuleBase.BuildFailure} list and no
         * mappable line here, only the message the runtime failure actually carried.
         */
        record Failed(String message) implements EvalOutcome {
        }
    }

    /** What one {@link #run} call produced - mapped to an {@code Outcome} by {@code QueryCommand}. */
    public sealed interface QueryOutcome {

        /** {@code columns} is this class's own declaration-order scan, never {@code getIdentifiers()}'s order. */
        record Matched(List<String> columns, List<Map<String, Object>> rows) implements QueryOutcome {
        }

        /** Mirrors {@link RuleBase.BuildResult.Rejected}; {@code preambleLineCount} is the preamble's line-count offset. */
        record Rejected(List<RuleBase.BuildFailure> failures, int preambleLineCount) implements QueryOutcome {
        }
    }

    /** What one {@link #runNamed} call produced - mapped to an {@code Outcome} by {@code QueryCommand}. */
    public sealed interface NamedQueryOutcome {

        /** {@code columns} is this class's own declared-hole-then-LHS-binding order, never {@code getIdentifiers()}'s. */
        record Matched(List<String> columns, List<Map<String, Object>> rows) implements NamedQueryOutcome {
        }

        /**
         * A shell-level rejection - wrong arity, an unevaluable argument, or a wrong-typed one
         * caught at evaluation - never a {@link RuleBase.BuildFailure} list, since nothing is
         * compiled here (the query already exists). Mirrors {@link
         * MatchOutcome.NotAddressable}'s own reasoning for a rejection that never reached the
         * compiler.
         */
        record Rejected(String message) implements NamedQueryOutcome {
        }
    }

    /**
     * {@code /delete <pattern>}, {@code /update <pattern> <value>}: resolves a pattern to the
     * fact objects it matches, always through a whole-fact binding - injected if the pattern
     * has none, the pattern's own identifier reused if it already does. Deliberately narrower
     * than {@link #run}: exactly one base pattern, no {@code and}/{@code or}/{@code not}/
     * {@code exists} - "which fact does a join address" has no answer this class could invent.
     *
     * @param pattern the user's own, unparsed constraint text - one pattern
     */
    public static MatchOutcome matchFacts(RuleBase ruleBase,
            PreambleBuilder.Preamble preamble, String pattern) {
        AddressRewrite rewrite = addressRewrite(pattern);
        if (rewrite.parsed() && !rewrite.addressable()) {
            return new MatchOutcome.NotAddressable();
        }

        int n = SEQUENCE.incrementAndGet();
        String queryName = "$addr$" + n;
        String path = ResourceNamer.syntheticPath("addr-%d.drl".formatted(n));
        String content = "%squery \"%s\"()%n%s%nend%n".formatted(preamble.text(), queryName, rewrite.lhsText());

        RuleBase.BuildResult result = ruleBase.add(path, content);
        if (result instanceof RuleBase.BuildResult.Rejected(var failures)) {
            return new MatchOutcome.Rejected(
                    withoutScaffolding(failures, queryName, null, null), preamble.lineCount());
        }
        if (!rewrite.parsed()) {
            // The probe itself could not parse this text (rare: if our own probe cannot, the
            // real preamble-wrapped build above almost never succeeds either - but if it
            // somehow does, there is still no discoverable binding to read a fact back
            // through, so this is the one shape matchFacts refuses even after a successful
            // build).
            ruleBase.remove(path);
            return new MatchOutcome.NotAddressable();
        }
        try {
            QueryResults results = ruleBase.session().getQueryResults(queryName);
            List<Object> facts = new ArrayList<>();
            for (QueryResultsRow row : results) {
                facts.add(row.get(rewrite.column()));
            }
            return new MatchOutcome.Matched(facts);
        } catch (RuntimeException | StackOverflowError e) {
            // post-M13 review X2, the same gap as {@link #run}'s: /delete, /update and /facts
            // all address facts through this method, and a constraint that throws while it is
            // evaluated was reported to the author as an internal error in the shell.
            return new MatchOutcome.Rejected(
                    List.of(evaluationFailure(e, queryName, path)), preamble.lineCount());
        } finally {
            // Removed always, including when reading the results somehow fails above - the
            // synthetic resource must never outlive this one call.
            ruleBase.remove(path);
        }
    }

    /** What one {@link #matchFacts} call produced - mapped to an {@code Outcome} by the {@code shell} package. */
    public sealed interface MatchOutcome {

        /** Every matching fact object, in query order - {@code List.of()} for zero matches, not an error shape. */
        record Matched(List<Object> facts) implements MatchOutcome {
        }

        /** The pattern reached the real compiler and it refused it - mirrors {@link QueryOutcome.Rejected}. */
        record Rejected(List<RuleBase.BuildFailure> failures, int preambleLineCount) implements MatchOutcome {
        }

        /**
         * {@code pattern} is not exactly one base pattern - {@code and}/{@code or}/{@code not}/
         * {@code exists}, more than one pattern, or text the probe could not structurally
         * parse at all. Decided entirely here, without depending on {@code Outcome} - the
         * {@code shell}-layer caller turns this into its own located rejection, the same way
         * {@code InsertCommand} already manufactures a diagnostic for a shape it refuses
         * before ever reaching the compiler.
         */
        record NotAddressable() implements MatchOutcome {
        }
    }

    // --------------------------------------------------------------------------- implicit binding

    private record Rewrite(String lhsText, List<String> columns, boolean parsed) {
    }

    private record PendingInsertion(int offsetInPatterns, String binding) {
    }

    /**
     * Best-effort: parses a throwaway probe resource - {@code patterns} wrapped in a minimal
     * query, never the real preamble or a real declared type, since this is a purely
     * structural question - to find every base pattern and its binding, if any. If the probe
     * itself cannot be parsed, {@code patterns} is returned unchanged and {@code parsed} is
     * {@code false}: the real diagnostic then comes from {@link RuleBase#add} alone, never
     * invented here.
     */
    private static Rewrite rewrite(String patterns) {
        String probePrefix = "package " + PACKAGE + ";\nquery \"$probe\"()\n";
        String candidate = probePrefix + patterns + "\nend\n";

        DrlParser parser = new DrlParser();
        PackageDescr probePackage;
        try {
            probePackage = parser.parse(false, candidate);
        } catch (DroolsParserException | RuntimeException e) {
            return new Rewrite(patterns, List.of(), false);
        }
        if (!parser.getErrors().isEmpty() || probePackage.getRules().isEmpty()) {
            return new Rewrite(patterns, List.of(), false);
        }

        RuleDescr probeQuery = probePackage.getRules().getFirst();
        AndDescr lhs = probeQuery.getLhs();
        if (lhs == null) {
            return new Rewrite(patterns, List.of(), false);
        }

        List<PatternDescr> patternDescrs = new ArrayList<>();
        collectReadablePatterns(lhs, patternDescrs);

        List<String> columns = new ArrayList<>();
        List<PendingInsertion> insertions = new ArrayList<>();
        int syntheticCount = 0;
        for (PatternDescr pattern : patternDescrs) {
            // getIdentifier() alone only ever reports a whole-fact binding ($p : Person(...));
            // a field-level one ($n : name, inside the parens) is a separate constraint descr,
            // which getAllBoundIdentifiers() also scans for (both, in that order, when both
            // are present) - e.g. Person($n : name, age > 25) has a null getIdentifier()
            // despite $n being a perfectly real, readable column.
            List<String> bound = pattern.getAllBoundIdentifiers();
            if (!bound.isEmpty()) {
                // Deduplicated, not simply appended: the same identifier reused across two
                // branches of an "or" (e.g. Person($n : name) or Order($n : buyer)) is one
                // column, not one per branch - getAllBoundIdentifiers() reports it once per
                // pattern regardless, so without this check the column list itself would
                // carry the duplicate even though only one branch's value is ever present on
                // a given row.
                for (String identifier : bound) {
                    if (!columns.contains(identifier)) {
                        columns.add(identifier);
                    }
                }
                continue;
            }
            syntheticCount++;
            String synthetic = "$row$" + syntheticCount;
            columns.add(synthetic);
            insertions.add(new PendingInsertion(pattern.getStartCharacter() - probePrefix.length(), synthetic));
        }

        StringBuilder rewritten = new StringBuilder(patterns);
        for (int i = insertions.size() - 1; i >= 0; i--) {
            PendingInsertion insertion = insertions.get(i);
            rewritten.insert(insertion.offsetInPatterns(), insertion.binding() + " : ");
        }
        return new Rewrite(rewritten.toString(), columns, true);
    }

    // --------------------------------------------------------------------------- pattern addressing

    /**
     * @param addressable {@code true} only when the probed LHS reduced to exactly one base
     *         pattern - meaningless when {@code parsed} is {@code false}
     */
    private record AddressRewrite(String lhsText, String column, boolean addressable, boolean parsed) {
    }

    /**
     * A different rewrite rule from {@link #rewrite}'s own: every base pattern gets a
     * whole-fact binding, not only an unbound one, and the probed LHS must reduce to
     * <em>exactly one</em> pattern - {@code and}/{@code or}/{@code not}/{@code exists}, or
     * more than one pattern, makes {@code addressable} {@code false} rather than collecting
     * several columns the way {@link #rewrite} would.
     */
    private static AddressRewrite addressRewrite(String pattern) {
        String probePrefix = "package " + PACKAGE + ";\nquery \"$probe\"()\n";
        String candidate = probePrefix + pattern + "\nend\n";

        DrlParser parser = new DrlParser();
        PackageDescr probePackage;
        try {
            probePackage = parser.parse(false, candidate);
        } catch (DroolsParserException | RuntimeException e) {
            return new AddressRewrite(pattern, null, false, false);
        }
        if (!parser.getErrors().isEmpty() || probePackage.getRules().isEmpty()) {
            return new AddressRewrite(pattern, null, false, false);
        }

        RuleDescr probeQuery = probePackage.getRules().getFirst();
        AndDescr lhs = probeQuery.getLhs();
        if (lhs == null || lhs.getDescrs().size() != 1
                || !(lhs.getDescrs().getFirst() instanceof PatternDescr onlyPattern)) {
            return new AddressRewrite(pattern, null, false, true);
        }

        if (onlyPattern.getIdentifier() != null) {
            return new AddressRewrite(pattern, onlyPattern.getIdentifier(), true, true);
        }
        String synthetic = "$row$1";
        int offset = onlyPattern.getStartCharacter() - probePrefix.length();
        String rewritten = pattern.substring(0, offset) + synthetic + " : " + pattern.substring(offset);
        return new AddressRewrite(rewritten, synthetic, true, true);
    }

    /**
     * Every base pattern in {@code descr} whose binding {@code QueryResultsRow} can actually
     * expose, in the order the text declares them.
     *
     * <p>A binding declared inside {@code not} or {@code exists} - explicit or, were this
     * method to synthesize one, implicit - compiles cleanly but is silently absent from
     * {@code QueryResults.getIdentifiers()}, and {@code QueryResultsRow.get(...)} throws
     * {@code IllegalArgumentException} for it. Not a parser-reach limitation implicit binding
     * could fix by trying harder: the engine itself has nothing to bind there, since
     * {@code not} succeeds exactly when no such fact exists and {@code exists} does not
     * isolate a specific one. This method therefore does not recurse into a
     * {@code NotDescr}/{@code ExistsDescr}/{@code ForallDescr} at all - no pattern inside one
     * contributes a column, bound or not, explicit or synthetic - rather than collecting a
     * binding this class could never safely read back.
     *
     * <p>A pattern inside an {@code OrDescr} branch <em>is</em> collected, from every branch,
     * exactly like any other pattern - this method does not special-case {@code OrDescr} at
     * all, unlike {@code Not}/{@code Exists}/{@code Forall}. Two consequences follow, both
     * handled past this method's own boundary rather than here:
     * <ul>
     * <li>The same identifier bound in more than one branch (e.g. {@code Person($n : name) or
     * Order($n : buyer)}) is collected once per branch that binds it - {@link #rewrite}
     * deduplicates it into a single column before it ever reaches a caller, since only one
     * branch's value is ever present on a given row regardless of how many branches share the
     * name.
     * <li>An <em>unbound</em> pattern inside an {@code or} branch still gets its own synthetic
     * binding, independently numbered per branch - DRL does not require every branch to bind
     * the same names when nothing reads the binding back, so this compiles cleanly, but a row
     * satisfying only one branch then has no value for the other branch's column. {@code
     * QueryResultsRow.get} throws {@code IllegalArgumentException} for exactly that identifier
     * on exactly that row - not on every row, only the ones whose satisfying branch excludes
     * that column - {@link #run} catches it there and reports {@code null}, the same notation
     * an ordinary unset field already renders as, rather than propagating the throw.
     * </ul>
     */
    private static void collectReadablePatterns(BaseDescr descr, List<PatternDescr> out) {
        if (descr instanceof PatternDescr pattern) {
            out.add(pattern);
        } else if (descr instanceof NotDescr || descr instanceof ExistsDescr || descr instanceof ForallDescr) {
            // Deliberately not recursed into - see this method's own Javadoc.
        } else if (descr instanceof ConditionalElementDescr conditionalElement) {
            for (BaseDescr child : conditionalElement.getDescrs()) {
                collectReadablePatterns(child, out);
            }
        }
    }
}
