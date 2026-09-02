package dev.kierat.drlshell.command;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.Shell;
import dev.kierat.drlshell.definitions.DiagnosticMapper;
import dev.kierat.drlshell.definitions.PreambleBuilder;
import dev.kierat.drlshell.definitions.Snippet;
import dev.kierat.drlshell.definitions.SnippetKind;
import dev.kierat.drlshell.definitions.SnippetStore;
import dev.kierat.drlshell.engine.RuleBase;
import dev.kierat.drlshell.memory.FactCodec;
import dev.kierat.drlshell.memory.QueryRunner;
import dev.kierat.drlshell.memory.QueryRunner.NamedQueryOutcome;
import dev.kierat.drlshell.memory.QueryRunner.QueryOutcome;

/**
 * {@code /query <patterns>} and {@code /query <name>(<args>)}: two paths behind one command,
 * split by whether the argument names an active {@link Snippet.Query}. A named invocation
 * runs directly through {@link QueryRunner#runNamed} - no resource added or removed;
 * everything else compiles into a transient, unnamed query (via {@link QueryRunner#run}) and
 * is discarded after running once.
 *
 * <p>Never touches {@code FactHandleRegistry}, or calls {@code session.insert} - the same "no
 * side effect to guard against" reasoning {@link FireCommand}'s own Javadoc states for firing,
 * applied here to a command that reads working memory (and, for the named path, {@code
 * SnippetStore}) and nothing else.
 */
final class QueryCommand implements ShellCommand {

    // A bare name, "name()", or "name(args)" - the shape a named-query invocation takes.
    // Deliberately permissive enough to also match a single-pattern ad-hoc query's own shape
    // (e.g. "Person(name == \"Ann\")"): the *name lookup* below is what actually distinguishes
    // the two forms, not the shape alone, so a false-positive shape match on an ad-hoc pattern
    // is harmless - that name is never an active Snippet.Query.
    private static final Pattern NAMED_QUERY_CALL =
            Pattern.compile("^([A-Za-z_]\\w*)\\s*(?:\\(([\\s\\S]*)\\))?$");

    // A Supplier, never the RuleBase itself - a rule base captured at construction is the one
    // /reset would have thrown away.
    private final Supplier<RuleBase> ruleBaseSupplier;
    private final Supplier<PreambleBuilder.Preamble> preambleSupplier;
    private final FactCodec factCodec;
    // Never a Supplier, unlike RuleBase: SnippetStore is never replaced, only RuleBase is.
    private final SnippetStore snippetStore;

    QueryCommand(Shell shell) {
        this.ruleBaseSupplier = shell::ruleBase;
        this.preambleSupplier = shell::rulePreamble;
        this.factCodec = shell.factCodec();
        this.snippetStore = shell.snippetStore();
    }

    @Override
    public String name() {
        return "query";
    }

    @Override
    public String syntax() {
        return "/query <name>(<args>) | [--wrap|--vertical] <patterns>";
    }

    @Override
    public String help() {
        return "Run a defined query by name, or left-hand-side patterns as a one-off query, and show what matches.";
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
        // Flags are /query's argument's own leading tokens - not trailing ones, since patterns
        // are free-form DRL that may legitimately contain anything after the first token,
        // which would make a trailing flag ambiguous with pattern text. Both may appear, in
        // either order, so each leading token is stripped in a loop rather than checked once
        // at a fixed position.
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
            // A located NoOp naming the conflict - never "last one wins", which would silently
            // discard half of what the user typed.
            return new Outcome.NoOp("--wrap and --vertical cannot both be given");
        }
        Outcome.Layout layout = vertical ? Outcome.Layout.VERTICAL
                : wrap ? Outcome.Layout.WRAP : Outcome.Layout.TABLE;
        String patterns = remainder.strip();

        if (patterns.isEmpty()) {
            // A located NoOp naming the problem, the same shape FireCommand already established
            // for a malformed argument - never a silent "nothing to query".
            return new Outcome.NoOp("/query requires at least one pattern");
        }

        Matcher callShape = NAMED_QUERY_CALL.matcher(patterns);
        if (callShape.matches()) {
            // QUERY's own name space (post-M11 review V1) - an unscoped lookup could answer
            // with a declared type sharing the name, fall through to the ad-hoc path below, and
            // fail with "Unable to resolve ObjectType", the exact defect US-23 was built to fix.
            Optional<Snippet> active = snippetStore.activeByName(SnippetKind.QUERY, callShape.group(1));
            if (active.isPresent() && active.get() instanceof Snippet.Query querySnippet) {
                return runNamedQuery(querySnippet, callShape.group(2), layout);
            }
        }

        QueryOutcome result = QueryRunner.run(ruleBase(), preambleSupplier.get(), patterns);
        return switch (result) {
            case QueryOutcome.Matched(var columns, var rows) -> toQueryResult(columns, rows, layout);
            case QueryOutcome.Rejected(var failures, var preambleLineCount) ->
                    toRejected(failures, preambleLineCount, patterns);
        };
    }

    /**
     * The named-query path: {@code querySnippet} is already installed - nothing here touches
     * {@code RuleBase}, {@code SnippetStore} or {@code FactHandleRegistry} - so unlike the
     * ad-hoc path above, no priming is needed (running a query never mutates or fires) and
     * there is no build to reject.
     */
    private Outcome runNamedQuery(Snippet.Query querySnippet, String rawArguments, Outcome.Layout layout) {
        NamedQueryOutcome result = QueryRunner.runNamed(ruleBase(), querySnippet, factCodec, rawArguments);
        return switch (result) {
            case NamedQueryOutcome.Matched(var columns, var rows) -> toQueryResult(columns, rows, layout);
            case NamedQueryOutcome.Rejected(var message) -> rejectedNamedQuery(message, querySnippet, rawArguments);
        };
    }

    /**
     * Mirrors {@code InsertCommand.rejectedOutcome}'s own precedent: a shell-level rejection
     * (wrong arity, an unevaluable or wrong-typed argument) that never reached the compiler is
     * still an {@code Outcome.Rejected}, not an {@code Outcome.NoOp} - the latter is
     * suppressible by {@code --quiet}, and a query that did not run because of a bad argument
     * is exactly as much an error as a rejected snippet.
     */
    private static Outcome rejectedNamedQuery(String message, Snippet.Query querySnippet, String rawArguments) {
        String sourceLine = querySnippet.definedName() + "(" + (rawArguments == null ? "" : rawArguments) + ")";
        return new Outcome.Rejected(List.of(new Outcome.Diagnostic(null, message, 1, null, sourceLine)));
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
     * binding, e.g. {@code $p : Person(...)}) renders as the full assignment-notation literal;
     * anything else (a scalar, a {@code String}, a collection) renders through {@code
     * FactCodec}'s own quoting/{@code null} rule. {@code FactCodec.renderAny} centralises this
     * - {@code /eval}'s own result needs the identical rule.
     */
    private String renderCell(Object value) {
        return factCodec.renderAny(value);
    }

    private Outcome toRejected(List<RuleBase.BuildFailure> failures, int preambleLineCount, String patterns) {
        List<Outcome.Diagnostic> diagnostics = failures.stream()
                .map(failure -> DiagnosticMapper.mapSyntheticQuery(failure, preambleLineCount, patterns))
                .toList();
        return new Outcome.Rejected(diagnostics);
    }

    /** The live rule base, resolved afresh at every use. */
    private RuleBase ruleBase() {
        return ruleBaseSupplier.get();
    }
}
