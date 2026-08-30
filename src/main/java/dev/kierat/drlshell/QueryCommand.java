package dev.kierat.drlshell;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import dev.kierat.drlshell.definitions.DiagnosticMapper;
import dev.kierat.drlshell.definitions.PreambleBuilder;
import dev.kierat.drlshell.engine.RuleBase;
import dev.kierat.drlshell.memory.FactCodec;
import dev.kierat.drlshell.memory.FieldValue;
import dev.kierat.drlshell.memory.QueryRunner;
import dev.kierat.drlshell.memory.QueryRunner.QueryOutcome;

/**
 * {@code /query <patterns>} (US-24): compiles the argument into a transient, unnamed query
 * (solution-design.adoc D-10, via {@link QueryRunner}) and reports its matches. The argument
 * is always read as ad-hoc patterns — no named-query dispatch exists yet, since no query can
 * be defined by name until `US-10` lands (`docs/tasks/M1/us-24.adoc` task `T1`).
 *
 * <p>Never touches {@code FactHandleRegistry}, {@code SnippetStore}, or calls
 * {@code session.insert} — the same "no side effect to guard against" reasoning
 * {@link FireCommand}'s own Javadoc states for firing, applied here to a command that reads
 * working memory and nothing else.
 */
final class QueryCommand implements ShellCommand {

    // D-22: a Supplier, never the RuleBase itself — a rule base captured at construction is the
    // one /reset would have thrown away.
    private final Supplier<RuleBase> ruleBaseSupplier;
    private final Runnable primeIfSafe;
    private final Supplier<PreambleBuilder.Preamble> preambleSupplier;
    private final FactCodec factCodec;

    QueryCommand(Supplier<RuleBase> ruleBase, Runnable primeIfSafe,
            Supplier<PreambleBuilder.Preamble> preambleSupplier, FactCodec factCodec) {
        this.ruleBaseSupplier = ruleBase;
        this.primeIfSafe = primeIfSafe;
        this.preambleSupplier = preambleSupplier;
        this.factCodec = factCodec;
    }

    @Override
    public String name() {
        return "query";
    }

    @Override
    public String syntax() {
        return "/query [--wrap|--vertical] <patterns>";
    }

    @Override
    public String help() {
        return "Run left-hand-side patterns as a one-off query and show what matches.";
    }

    @Override
    public String topic() {
        return "Querying";
    }

    @Override
    public String example() {
        return "/query adults(18)";
    }

    @Override
    public Outcome execute(String arguments) {
        String remainder = arguments.strip();
        boolean wrap = false;
        boolean vertical = false;
        // Flags are /query's argument's own leading tokens (US-25 task T1) — not trailing
        // ones, since patterns are free-form DRL that may legitimately contain anything after
        // the first token, which would make a trailing flag ambiguous with pattern text. Both
        // may appear, in either order, so each leading token is stripped in a loop rather than
        // checked once at a fixed position.
        while (true) {
            if (hasLeadingFlag(remainder, "--wrap")) {
                wrap = true;
                remainder = stripLeadingFlag(remainder, "--wrap");
            } else if (hasLeadingFlag(remainder, "--vertical")) {
                vertical = true;
                remainder = stripLeadingFlag(remainder, "--vertical");
            } else {
                break;
            }
        }
        if (wrap && vertical) {
            // A located NoOp naming the conflict (P-10) — never "last one wins", which would
            // silently discard half of what the user typed (US-25 task T1).
            return new Outcome.NoOp("--wrap and --vertical cannot both be given");
        }
        Outcome.Layout layout = vertical ? Outcome.Layout.VERTICAL
                : wrap ? Outcome.Layout.WRAP : Outcome.Layout.TABLE;
        String patterns = remainder.strip();

        if (patterns.isEmpty()) {
            // A located NoOp naming the problem (P-10), the same shape FireCommand already
            // established for a malformed argument — never a silent "nothing to query".
            return new Outcome.NoOp("/query requires at least one pattern");
        }

        QueryOutcome result = QueryRunner.run(ruleBase(), primeIfSafe, preambleSupplier.get(), patterns);
        return switch (result) {
            case QueryOutcome.Matched(var columns, var rows) -> toQueryResult(columns, rows, layout);
            case QueryOutcome.Rejected(var failures, var preambleLineCount) ->
                    toRejected(failures, preambleLineCount, patterns);
        };
    }

    private static boolean hasLeadingFlag(String remainder, String flag) {
        return remainder.equals(flag) || remainder.startsWith(flag + " ") || remainder.startsWith(flag + "\t");
    }

    private static String stripLeadingFlag(String remainder, String flag) {
        return remainder.equals(flag) ? "" : remainder.substring(flag.length()).strip();
    }

    private Outcome toQueryResult(List<String> columns, List<Map<String, Object>> matchedRows, Outcome.Layout layout) {
        List<Outcome.QueryRow> rows = new ArrayList<>();
        for (var row : matchedRows) {
            List<Outcome.FieldValue> cells = new ArrayList<>();
            for (String column : columns) {
                cells.add(new Outcome.FieldValue(column, renderCell(row.get(column))));
            }
            rows.add(new Outcome.QueryRow(cells));
        }
        return new Outcome.QueryResult(columns, rows, layout);
    }

    /**
     * A bound value that is an instance of a currently-resolvable declared type (a whole-fact
     * binding, e.g. {@code $p : Person(...)}) renders as the full assignment-notation literal,
     * the same {@code factLiteral} every other fact rendering uses; anything else (a scalar, a
     * {@code String}, a collection) renders through {@code FactCodec}'s own quoting/{@code
     * null} rule. Told apart via {@code FactCodec.isDeclaredType}, not via {@code
     * fieldsOf(value).isEmpty()} — an empty field list alone cannot distinguish a genuine
     * scalar from a declared type with zero fields (e.g. a marker type), and the two must
     * still render differently: {@code Type()}, not the engine's own generated
     * {@code toString()} (found running the shell, milestone review F6).
     */
    private String renderCell(Object value) {
        if (value == null) {
            return FactCodec.renderValue(null);
        }
        if (!factCodec.isDeclaredType(value)) {
            return FactCodec.renderValue(value);
        }
        List<FieldValue> fields = factCodec.fieldsOf(value);
        String fieldList = fields.stream()
                .map(f -> f.name() + "=" + f.renderedValue())
                .reduce((a, b) -> a + ", " + b)
                .map(joined -> "(" + joined + ")")
                .orElse("()");
        return value.getClass().getSimpleName() + fieldList;
    }

    private Outcome toRejected(List<RuleBase.BuildFailure> failures, int preambleLineCount, String patterns) {
        List<Outcome.Diagnostic> diagnostics = failures.stream()
                .map(failure -> DiagnosticMapper.mapSyntheticQuery(failure, preambleLineCount, patterns))
                .toList();
        return new Outcome.Rejected(diagnostics);
    }

    /** The live rule base, resolved afresh at every use — D-22. */
    private RuleBase ruleBase() {
        return ruleBaseSupplier.get();
    }
}
