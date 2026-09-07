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
 * split by whether the argument names an active query snippet. A named invocation runs directly
 * against the already-installed resource, adding and removing nothing. Everything else compiles
 * into a transient, unnamed query and is discarded after running once.
 *
 * <p>Never touches the fact-handle registry and never inserts: it reads working memory, and for
 * the named path the snippet store, and nothing else.
 */
final class QueryCommand implements ShellCommand {

    // A bare name, "name()", or "name(args)" - the shape a named-query invocation takes.
    // Deliberately permissive enough to also match a single-pattern ad-hoc query, because the
    // name lookup below is what actually distinguishes the two forms. A false-positive shape
    // match on an ad-hoc pattern is harmless: that name is never an active query.
    private static final Pattern NAMED_QUERY_CALL =
            Pattern.compile("^([A-Za-z_]\\w*)\\s*(?:\\(([\\s\\S]*)\\))?$");

    // A Supplier, never the RuleBase itself - a rule base captured at construction is the one
    // /reset would have thrown away.
    private final Supplier<RuleBase> ruleBaseSupplier;
    private final Supplier<RuleBase.Preamble> preambleSupplier;
    private final FactCodec factCodec;
    // Never a Supplier, unlike the rule base: the snippet store is never replaced.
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
    public boolean needsLocalContent() {
        return true;
    }

    @Override
    public Outcome execute(String arguments) {
        String remainder = arguments.strip();
        boolean wrap = false;
        boolean vertical = false;
        // Flags are leading tokens, not trailing ones: patterns are free-form DRL that may
        // legitimately contain anything after the first token, which would make a trailing flag
        // ambiguous with pattern text. Both may appear in either order, so each leading token is
        // stripped in a loop rather than checked once at a fixed position.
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
            // Naming the conflict, never "last one wins", which would silently discard half of
            // what the author typed.
            return new Outcome.NoOp("--wrap and --vertical cannot both be given");
        }
        Outcome.Layout layout = vertical ? Outcome.Layout.VERTICAL
                : wrap ? Outcome.Layout.WRAP : Outcome.Layout.TABLE;
        String patterns = remainder.strip();

        if (patterns.isEmpty()) {
            // Naming the problem, never a silent "nothing to query".
            return new Outcome.NoOp("/query requires at least one pattern");
        }

        Matcher callShape = NAMED_QUERY_CALL.matcher(patterns);
        if (callShape.matches()) {
            // Scoped to the query name space. An unscoped lookup could answer with a declared
            // type sharing the name, fall through to the ad-hoc path below, and fail with
            // "Unable to resolve ObjectType" - blaming the query's own name for not being a
            // fact type.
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
     * The named path: the query is already installed, so nothing here touches the rule base,
     * the snippet store or the registry. There is no build to reject and nothing to flush,
     * because running a query neither mutates nor fires.
     */
    private Outcome runNamedQuery(Snippet.Query querySnippet, String rawArguments, Outcome.Layout layout) {
        NamedQueryOutcome result = QueryRunner.runNamed(ruleBase(), querySnippet.definedName(),
                querySnippet.verbatimSource(), factCodec, rawArguments);
        return switch (result) {
            case NamedQueryOutcome.Matched(var columns, var rows) -> toQueryResult(columns, rows, layout);
            case NamedQueryOutcome.Rejected(var message) -> rejectedNamedQuery(message, querySnippet, rawArguments);
        };
    }

    /**
     * A shell-level rejection - wrong arity, or an unevaluable or wrong-typed argument - that
     * never reached the compiler is still a rejection rather than a warning. A warning is
     * suppressible by {@code --quiet}, and a query that did not run because of a bad argument is
     * exactly as much an error as a rejected snippet.
     */
    private static Outcome rejectedNamedQuery(String message, Snippet.Query querySnippet, String rawArguments) {
        String sourceLine = querySnippet.definedName() + "(" + (rawArguments == null ? "" : rawArguments) + ")";
        return Outcome.Rejected.of(message, sourceLine);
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
     * A bound value that is an instance of a currently resolvable declared type - a whole-fact
     * binding - renders as the full assignment-notation literal. Anything else renders through
     * the codec's quoting and null rule. That rule is shared, because {@code /eval}'s result
     * needs exactly the same one.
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
