package dev.kierat.drlshell.memory;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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

import dev.kierat.drlshell.definitions.PreambleBuilder;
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
        if (result instanceof RuleBase.BuildResult.Rejected rejected) {
            return new QueryOutcome.Rejected(rejected.failures(), preamble.lineCount());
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

    /** What one {@link #run} call produced — mapped to an {@code Outcome} by {@code QueryCommand}. */
    public sealed interface QueryOutcome {

        /** {@code columns} is this class's own declaration-order scan, never {@code getIdentifiers()}'s order. */
        record Matched(List<String> columns, List<Map<String, Object>> rows) implements QueryOutcome {
        }

        /** Mirrors {@link RuleBase.BuildResult.Rejected}; {@code preambleLineCount} is C-4's own offset. */
        record Rejected(List<RuleBase.BuildFailure> failures, int preambleLineCount) implements QueryOutcome {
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
