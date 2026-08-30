package dev.kierat.drlshell.memory;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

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
import dev.kierat.drlshell.definitions.Snippet;
import dev.kierat.drlshell.engine.RuleBase;

/**
 * `/query <patterns>` (US-24), solution-design.adoc D-10's own machinery built for real: an
 * ad-hoc query becomes {@code query "$adhoc$<n>"() <patterns> end}, added incrementally, run
 * once, and removed — always, whether running it succeeds or not. Never a {@code Snippet}:
 * never visible to {@code /list}, {@code /rules} or {@code /save} (D-10).
 *
 * <p>Two `kie-api`/`drools-drl-parser` findings, both verified empirically before this class
 * was written (US-24 task T2, P-3) and recorded in {@code solution-design.adoc}, shape it:
 *
 * <ul>
 * <li><b>C-10 reaches a query, not only a rule.</b> A fact inserted but never fired over is
 * matched twice by the first query later added for it — the identical defect
 * {@code solution-design.adoc} `C-10` already documents for a rule, now found to reach a
 * second kind of construct. {@link #run} therefore primes before {@link RuleBase#add}, via
 * the exact same {@code Runnable} `Shell.submitRule` already uses for a rule
 * ({@code Shell.primeAgendaIfSafe}), rather than a second, independently-maintained safety
 * check.
 * <li><b>{@code QueryResults.getIdentifiers()}'s order is not declaration order.</b> Verified:
 * it tracks the identifier names themselves (consistent with an unordered, hash-keyed
 * collection internally), not their position in the pattern text. Column order is instead
 * derived by this class's own {@code drools-drl-parser} scan of the pattern text — the same
 * scan that finds each unbound pattern for implicit binding — never from
 * {@code getIdentifiers()}, which is used only as a graceful fallback if that scan itself
 * could not parse the text (in which case {@code RuleBase.add}'s own compiler error is what
 * actually gets reported to the user; this class never invents a diagnostic the real compiler
 * did not raise).
 * <li><b>A binding inside {@code not}/{@code exists} compiles but cannot be read back.</b>
 * Verified directly: {@code not $x : Order(...)} (or {@code exists}) installs cleanly,
 * {@code $x} is silently absent from {@code getIdentifiers()}, and
 * {@code QueryResultsRow.get("$x")} throws {@code IllegalArgumentException}. Not a defect to
 * work around — {@code not} succeeds exactly when no such fact exists and {@code exists} does
 * not isolate one, so there is genuinely nothing for a row to carry there. {@link
 * #collectReadablePatterns} therefore never descends into a {@code NotDescr}/{@code
 * ExistsDescr}/{@code ForallDescr} at all: no pattern inside one becomes a column, bound or
 * not, explicit or synthetic — the one case this class narrows the story's "the shell binds
 * each pattern's fact implicitly" scenario, and it narrows it because the engine leaves
 * nothing to bind, not because the scan cannot reach that far.
 * </ul>
 *
 * <p>Implicit binding (the story's own "No bound variables" scenario) reaches a top-level or
 * {@code and}/{@code or}-nested base pattern with no {@code $x :} prefix, rewriting it with a
 * synthetic {@code $row$<n> :} binding inserted at the exact offset {@code drools-drl-parser}
 * reports for that pattern — this project's first real caller of that parser (D-6 reserved it
 * for exactly this kind of structural question, never a hand-rolled scanner). Two further,
 * accepted boundaries, both documented on {@link #collectReadablePatterns} rather than chased
 * further: an unbound pattern inside a multi-branch {@code or} draws its own,
 * independently-numbered synthetic binding per branch, since this class does not unify
 * synthetic names across branches — a row satisfying only one branch then has nothing for the
 * other branch's column, reported as {@code null} by {@link #readCell} rather than thrown
 * (milestone review F3); and a pattern that is itself the source of a {@code from}/
 * {@code accumulate} clause (nested inside {@code PatternDescr#getSource()}) is not reached by
 * this walk at all — reachable only through the outer pattern's own binding, which every
 * meaningful {@code from}/{@code accumulate} usage already supplies.
 */
public final class QueryRunner {

    private static final AtomicInteger SEQUENCE = new AtomicInteger();
    private static final String PACKAGE = "shell";

    private QueryRunner() {
    }

    /**
     * @param primeIfSafe closes the query-specific extension of C-10 — must be called
     *         immediately before {@link RuleBase#add}, never skipped and never reordered
     * @param preamble the same preamble policy {@code Shell} applies to a rule resource (C-1)
     * @param patterns the user's own, unparsed LHS text
     */
    public static QueryOutcome run(RuleBase ruleBase, Runnable primeIfSafe,
            PreambleBuilder.Preamble preamble, String patterns) {
        Rewrite rewrite = rewrite(patterns);
        int n = SEQUENCE.incrementAndGet();
        String queryName = "$adhoc$" + n;
        String path = "src/main/resources/" + PACKAGE + "/adhoc-" + n + ".drl";
        String content = preamble.text() + "query \"" + queryName + "\"()\n"
                + rewrite.lhsText() + "\nend\n";

        primeIfSafe.run();
        RuleBase.BuildResult result = ruleBase.add(path, content);
        if (result instanceof RuleBase.BuildResult.Rejected(var failures)) {
            return new QueryOutcome.Rejected(failures, preamble.lineCount());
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
        } finally {
            // D-10: removed always, including when reading the results somehow fails above —
            // the synthetic resource must never outlive this one call.
            ruleBase.remove(path);
        }
    }

    /**
     * {@code /query <name>(<args>)} (US-23): runs an already-defined named query directly
     * through {@code session.getQueryResults(name, args...)} — no transient resource, nothing
     * written to the {@code KieFileSystem}, unlike {@link #run}'s ad-hoc path (D-10): the query
     * already exists, so there is nothing to add and nothing to remove.
     *
     * <p><b>Column selection</b> (`docs/tasks/M5/milestone-a-complete-rule-language.adoc`'s own
     * {@code <<query-columns>>}, measured): every declared parameter invoked as an output hole
     * (`?out` or `_`), in declared order, followed by every identifier the query's own LHS
     * binds — found by parsing the snippet's own {@code verbatimSource} the same structural way
     * {@link #rewrite} already parses ad-hoc pattern text (D-6), reusing {@link
     * #collectReadablePatterns}'s existing walk. Never from {@code QueryResults
     * .getIdentifiers()}, whose order is measured not to be declaration order. A <em>bound</em>
     * (non-hole) parameter is deliberately excluded even though it remains a real, readable
     * identifier: that exclusion is the whole of the story's "one column per bound declaration"
     * reading.
     *
     * <p>Three ways this can be rejected before or during the call, each a shell-level {@link
     * NamedQueryOutcome.Rejected} rather than an uncaught exception (P-6): wrong arity (checked
     * up front, before evaluating anything — cheaper and more informative than the engine's own
     * "wrong number of arguments" message, which names neither the parameter names nor their
     * types); an argument expression that fails to evaluate; and a wrong-typed argument, caught
     * only when {@code getQueryResults} itself throws (measured: {@code
     * org.drools.mvel.ConstraintEvaluationException}, naming an internal resource path a user
     * never wrote) — deliberately not pre-validated against the declared parameter types, since
     * the engine's own evaluation is what MVEL's value already has to agree with regardless
     * (`<<query-columns>>`'s own "must check types up front or map this", mapped here).
     *
     * @param factCodec evaluates each non-hole argument expression (US-23) — never used to
     *         construct or read a fact here, only a bare value
     * @param rawArguments the user's own, unparsed argument-list text — {@code null} or blank
     *         for a bare {@code name} or {@code name()} invocation
     */
    public static NamedQueryOutcome runNamed(RuleBase ruleBase, Snippet.Query querySnippet,
            FactCodec factCodec, String rawArguments) {
        Optional<QuerySignature> parsedSignature = QuerySignature.parse(querySnippet.verbatimSource());
        if (parsedSignature.isEmpty()) {
            // Never reached in practice — this snippet already compiled — but P-6's "execute
            // never throws" is carried into this layer too rather than assumed.
            return new NamedQueryOutcome.Rejected(
                    "cannot read query \"" + querySnippet.definedName() + "\"'s own signature");
        }
        QuerySignature signature = parsedSignature.get();
        List<String> argumentTexts = FactCodec.splitTopLevel(rawArguments == null ? "" : rawArguments, ',');

        if (argumentTexts.size() != signature.parameters().size()) {
            return new NamedQueryOutcome.Rejected("query \"" + signature.definedName() + "\" expects "
                    + signature.parameters().size() + " argument(s): " + signature.parameterListText()
                    + " — got " + argumentTexts.size());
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
                return new NamedQueryOutcome.Rejected("query \"" + signature.definedName() + "\" "
                        + signature.parameterListText() + ": argument " + (i + 1) + " ('" + text
                        + "') " + e.getMessage());
            }
        }

        List<String> columns = namedQueryColumns(signature, holes, querySnippet.verbatimSource());

        QueryResults results;
        try {
            results = ruleBase.session().getQueryResults(signature.definedName(), arguments);
        } catch (RuntimeException e) {
            return new NamedQueryOutcome.Rejected("query \"" + signature.definedName() + "\" "
                    + signature.parameterListText() + ": " + e.getMessage());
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
            if (holes.get(i)) {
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
     * Every identifier the query's own LHS binds, in text order, deduplicated — a purely
     * structural parse (D-6), the package line alone, never the real preamble: this asks only
     * "what does this text bind", not "does it compile against the live session", the same
     * scope {@link #rewrite}'s own probe already keeps. {@code List.of()} if the probe itself
     * cannot parse (never reached in practice — {@code verbatimSource} already compiled as part
     * of the live rule base — but the real diagnostic then comes from nowhere here, which is
     * safer than inventing one).
     */
    private static List<String> lhsBoundIdentifiers(String verbatimSource) {
        DrlParser parser = new DrlParser();
        PackageDescr parsed;
        try {
            parsed = parser.parse(false, "package " + PACKAGE + ";\n" + verbatimSource);
        } catch (DroolsParserException | RuntimeException e) {
            return List.of();
        }
        if (!parser.getErrors().isEmpty() || parsed.getRules().isEmpty()) {
            return List.of();
        }
        AndDescr lhs = parsed.getRules().get(0).getLhs();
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
     * nothing bound to it — the case for an {@code or}'s own branch that did not match: every
     * branch's pattern is a column (this class does not unify synthetic or explicit bindings
     * across branches beyond the one dedup {@link #rewrite} already performs), but a row
     * satisfying only one branch has nothing to bind for the other, and {@link
     * QueryResultsRow#get} throws {@code IllegalArgumentException} for exactly that identifier
     * on exactly that row (verified empirically, US-24 task T2 amendment: not every row, only
     * the ones whose satisfying branch does not carry that column) — never for a genuinely
     * unknown column name, which {@code columns} could not contain in the first place. Reported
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
     * {@code /eval <expression>} (US-09): evaluates {@code expression} once, in the session's
     * type context, through the identical transient-query mechanism {@link #run} already uses
     * — not MVEL, which `solution-design.adoc`'s Open Question 6 originally assumed but which
     * is measured unable to reach a DRL function at all (no loadable class exists for one,
     * even though {@code KiePackage.getFunctionNames()} reports it).
     *
     * <p>Wrapped in {@code java.util.Collections.singletonList((Object) (...))} rather than a
     * bare {@code from (...)} — the milestone plan's own {@code <<eval>>} measurements found
     * bare {@code from} flattens a returned collection into one row per element (in reverse
     * order) and rejects a {@code void}-returning call outright at build time. The wrapper
     * closes both: a collection becomes one row holding the list itself, and a {@code void}
     * call compiles, runs its side effect, and reports no value — indistinguishable from a
     * genuine {@code null} result, which is `/eval`'s one stated limitation
     * (`docs/user-stories.adoc`'s own {@code NOTE} beside `US-09`'s scenarios).
     *
     * <p>No preamble beyond the package line: an expression is evaluated in the session's
     * <em>type</em> context (declared types, functions), never against a particular global —
     * `US-11` has not yet given this anything to disagree with, and when it does, `/eval`'s own
     * preamble policy is a question for that story, not this one to anticipate (`P-4`).
     */
    public static EvalOutcome evaluate(RuleBase ruleBase, String expression) {
        int n = SEQUENCE.incrementAndGet();
        String queryName = "$eval$" + n;
        String path = "src/main/resources/" + PACKAGE + "/eval-" + n + ".drl";
        String content = "package " + PACKAGE + ";\n"
                + "query \"" + queryName + "\"()\n"
                + "    $result : Object() from java.util.Collections.singletonList((Object) ("
                + expression + "))\n"
                + "end\n";

        RuleBase.BuildResult result = ruleBase.add(path, content);
        if (result instanceof RuleBase.BuildResult.Rejected(var failures)) {
            return new EvalOutcome.Rejected(failures, 1);
        }
        try {
            QueryResults results = ruleBase.session().getQueryResults(queryName);
            var rows = results.iterator();
            Object value = rows.hasNext() ? rows.next().get("$result") : null;
            return new EvalOutcome.Evaluated(value);
        } catch (RuntimeException e) {
            // Measured: a function that throws at runtime surfaces here, not as a build
            // failure — the expression itself compiled fine (US-09's own "Call a function
            // directly" scenario has no trigger for this, but a real function body can throw
            // just as a rule's consequence can).
            return new EvalOutcome.Failed(e.getMessage());
        } finally {
            // D-10: removed always, including when reading the result somehow fails above —
            // the synthetic resource must never outlive this one call.
            ruleBase.remove(path);
        }
    }

    /** What one {@link #evaluate} call produced — mapped to an {@code Outcome} by {@code EvalCommand}. */
    public sealed interface EvalOutcome {

        /**
         * {@code value} is the expression's own boxed result, or {@code null} for both a
         * genuinely {@code null}-returning expression and a {@code void} one — the one
         * distinction `/eval` cannot recover (see {@link #evaluate}'s own Javadoc).
         */
        record Evaluated(Object value) implements EvalOutcome {
        }

        /** Mirrors {@link RuleBase.BuildResult.Rejected}; {@code preambleLineCount} is C-4's own offset. */
        record Rejected(List<RuleBase.BuildFailure> failures, int preambleLineCount) implements EvalOutcome {
        }

        /**
         * The expression compiled but threw at runtime — a function it called failed, say.
         * Distinct from {@link Rejected}: there is no {@code RuleBase.BuildFailure} list and no
         * mappable line here, only the message the runtime failure actually carried.
         */
        record Failed(String message) implements EvalOutcome {
        }
    }

    /** What one {@link #run} call produced — mapped to an {@code Outcome} by {@code QueryCommand}. */
    public sealed interface QueryOutcome {

        /** {@code columns} is this class's own declaration-order scan, never {@code getIdentifiers()}'s order. */
        record Matched(List<String> columns, List<Map<String, Object>> rows) implements QueryOutcome {
        }

        /** Mirrors {@link RuleBase.BuildResult.Rejected}; {@code preambleLineCount} is C-4's own offset. */
        record Rejected(List<RuleBase.BuildFailure> failures, int preambleLineCount) implements QueryOutcome {
        }
    }

    /** What one {@link #runNamed} call produced — mapped to an {@code Outcome} by {@code QueryCommand}. */
    public sealed interface NamedQueryOutcome {

        /** {@code columns} is this class's own declared-hole-then-LHS-binding order, never {@code getIdentifiers()}'s. */
        record Matched(List<String> columns, List<Map<String, Object>> rows) implements NamedQueryOutcome {
        }

        /**
         * A shell-level rejection — wrong arity, an unevaluable argument, or a wrong-typed one
         * caught at evaluation — never a {@link RuleBase.BuildFailure} list, since nothing is
         * compiled here (D-10: the query already exists). Mirrors {@link
         * MatchOutcome.NotAddressable}'s own reasoning for a rejection that never reached the
         * compiler.
         */
        record Rejected(String message) implements NamedQueryOutcome {
        }
    }

    /**
     * {@code /delete <pattern>}, {@code /update <pattern> <value>} (US-19): resolves a pattern
     * to the fact objects it matches, always through a whole-fact binding — injected if the
     * pattern has none, the pattern's own identifier reused if it already does. Deliberately
     * narrower than {@link #run}: exactly one base pattern, no {@code and}/{@code or}/
     * {@code not}/{@code exists} — nothing in {@code US-19}'s own scenarios needs more, and
     * "which fact does a join address" has no answer this class could invent.
     *
     * @param primeIfSafe the same C-10 extension {@link #run} already requires — called
     *         immediately before {@link RuleBase#add}, never skipped and never reordered
     * @param pattern the user's own, unparsed constraint text — one pattern
     */
    public static MatchOutcome matchFacts(RuleBase ruleBase, Runnable primeIfSafe,
            PreambleBuilder.Preamble preamble, String pattern) {
        AddressRewrite rewrite = addressRewrite(pattern);
        if (rewrite.parsed() && !rewrite.addressable()) {
            return new MatchOutcome.NotAddressable();
        }

        int n = SEQUENCE.incrementAndGet();
        String queryName = "$addr$" + n;
        String path = "src/main/resources/" + PACKAGE + "/addr-" + n + ".drl";
        String content = preamble.text() + "query \"" + queryName + "\"()\n"
                + rewrite.lhsText() + "\nend\n";

        primeIfSafe.run();
        RuleBase.BuildResult result = ruleBase.add(path, content);
        if (result instanceof RuleBase.BuildResult.Rejected(var failures)) {
            return new MatchOutcome.Rejected(failures, preamble.lineCount());
        }
        if (!rewrite.parsed()) {
            // The probe itself could not parse this text (rare: if our own probe cannot, the
            // real preamble-wrapped build above almost never succeeds either — but if it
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
        } finally {
            // D-10: removed always, including when reading the results somehow fails above —
            // the synthetic resource must never outlive this one call.
            ruleBase.remove(path);
        }
    }

    /** What one {@link #matchFacts} call produced — mapped to an {@code Outcome} by the {@code shell} package. */
    public sealed interface MatchOutcome {

        /** Every matching fact object, in query order — {@code List.of()} for zero matches, not an error shape. */
        record Matched(List<Object> facts) implements MatchOutcome {
        }

        /** The pattern reached the real compiler and it refused it — mirrors {@link QueryOutcome.Rejected}. */
        record Rejected(List<RuleBase.BuildFailure> failures, int preambleLineCount) implements MatchOutcome {
        }

        /**
         * {@code pattern} is not exactly one base pattern — {@code and}/{@code or}/{@code not}/
         * {@code exists}, more than one pattern, or text the probe could not structurally
         * parse at all. Decided entirely here, without depending on {@code Outcome} (P-14's
         * layering) — the {@code shell}-layer caller turns this into its own located
         * rejection, the same way {@code InsertCommand} already manufactures a diagnostic for
         * a shape it refuses before ever reaching the compiler.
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
     * Best-effort: parses a throwaway probe resource — {@code patterns} wrapped in a minimal
     * query, never the real preamble or a real declared type, since this is a purely
     * structural question (D-6) — to find every base pattern and its binding, if any. If the
     * probe itself cannot be parsed, {@code patterns} is returned unchanged and
     * {@code parsed} is {@code false}: the real diagnostic then comes from {@link RuleBase#add}
     * alone, never invented here.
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

        RuleDescr probeQuery = probePackage.getRules().get(0);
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
            // are present) — verified directly: Person($n : name, age > 25) has a null
            // getIdentifier() despite $n being a perfectly real, readable column.
            List<String> bound = pattern.getAllBoundIdentifiers();
            if (!bound.isEmpty()) {
                // Deduplicated, not simply appended: the same identifier reused across two
                // branches of an "or" (e.g. Person($n : name) or Order($n : buyer)) is one
                // column, not one per branch — verified empirically (US-24 task T2 amendment)
                // that getAllBoundIdentifiers() reports it once per pattern regardless, so
                // without this check the column list itself would carry the duplicate even
                // though only one branch's value is ever present on a given row.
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
     *         pattern — meaningless when {@code parsed} is {@code false}
     */
    private record AddressRewrite(String lhsText, String column, boolean addressable, boolean parsed) {
    }

    /**
     * A different rewrite rule from {@link #rewrite}'s own (US-19, milestone-correcting-a-
     * scenario.adoc's own note on the difference): every base pattern gets a whole-fact
     * binding, not only an unbound one, and the probed LHS must reduce to <em>exactly one</em>
     * pattern — {@code and}/{@code or}/{@code not}/{@code exists}, or more than one pattern,
     * makes {@code addressable} {@code false} rather than collecting several columns the way
     * {@link #rewrite} would.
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

        RuleDescr probeQuery = probePackage.getRules().get(0);
        AndDescr lhs = probeQuery.getLhs();
        if (lhs == null || lhs.getDescrs().size() != 1
                || !(lhs.getDescrs().get(0) instanceof PatternDescr onlyPattern)) {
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
     * <p>Verified empirically (US-24 task T2, {@code AdHocQueryContractTest}): a binding
     * declared inside {@code not} or {@code exists} — explicit or, were this method to
     * synthesize one, implicit — compiles cleanly but is silently absent from {@code
     * QueryResults.getIdentifiers()}, and {@code QueryResultsRow.get(...)} throws {@code
     * IllegalArgumentException} for it. Not a parser-reach limitation implicit binding could
     * fix by trying harder: the engine itself has nothing to bind there, since {@code not}
     * succeeds exactly when no such fact exists and {@code exists} does not isolate a specific
     * one. This method therefore does not recurse into a {@code NotDescr}/{@code ExistsDescr}/
     * {@code ForallDescr} at all — no pattern inside one contributes a column, bound or not,
     * explicit or synthetic — rather than collecting a binding this class could never safely
     * read back.
     *
     * <p>A pattern inside an {@code OrDescr} branch <em>is</em> collected, from every branch,
     * exactly like any other pattern — this method does not special-case {@code OrDescr} at
     * all, unlike {@code Not}/{@code Exists}/{@code Forall}. Two consequences follow, both
     * handled past this method's own boundary rather than here:
     * <ul>
     * <li>The same identifier bound in more than one branch (e.g. {@code Person($n : name) or
     * Order($n : buyer)}) is collected once per branch that binds it — {@link #rewrite}
     * deduplicates it into a single column before it ever reaches a caller, since only one
     * branch's value is ever present on a given row regardless of how many branches share the
     * name.
     * <li>An <em>unbound</em> pattern inside an {@code or} branch still gets its own synthetic
     * binding, independently numbered per branch — DRL does not require every branch to bind
     * the same names when nothing reads the binding back, so this compiles cleanly, but a row
     * satisfying only one branch then has no value for the other branch's column. {@code
     * QueryResultsRow.get} throws {@code IllegalArgumentException} for exactly that identifier
     * on exactly that row (verified: not on every row, only the ones whose satisfying branch
     * excludes that column) — {@link #run} catches it there and reports {@code null}, the same
     * notation an ordinary unset field already renders as, rather than propagating the throw.
     * </ul>
     */
    private static void collectReadablePatterns(BaseDescr descr, List<PatternDescr> out) {
        if (descr instanceof PatternDescr pattern) {
            out.add(pattern);
        } else if (descr instanceof NotDescr || descr instanceof ExistsDescr || descr instanceof ForallDescr) {
            // Deliberately not recursed into — see this method's own Javadoc.
        } else if (descr instanceof ConditionalElementDescr conditionalElement) {
            for (BaseDescr child : conditionalElement.getDescrs()) {
                collectReadablePatterns(child, out);
            }
        }
    }
}
