package dev.kierat.drlshell.command;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

import org.jspecify.annotations.Nullable;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.PatternAddress;
import dev.kierat.drlshell.Shell;
import dev.kierat.drlshell.engine.RuleBase;
import dev.kierat.drlshell.memory.FactHandleRegistry;
import dev.kierat.drlshell.spi.AwaitResult;
import dev.kierat.drlshell.spi.Engine;
import dev.kierat.drlshell.spi.FactRef;
import dev.kierat.drlshell.spi.FactSnapshot;
import dev.kierat.drlshell.spi.LimitedFacts;
import dev.kierat.drlshell.spi.OperationBoundary;
import dev.kierat.drlshell.spi.Primitive;
import dev.kierat.drlshell.spi.ReadBudget;

/**
 * {@code /facts [<TypeName> | $N | <pattern>]}: reads working memory back, in four shapes -
 * every live fact, every fact of one type, every fact matching a pattern, or one fact in full.
 *
 * <p>Never mutates. Every branch reads through {@link Engine}, and none inserts or retracts, so
 * failure cannot corrupt session state structurally, with no rollback path needed.
 * {@link Engine#facts} reconciles the fact-handle registry first: pure bookkeeping that assigns
 * an id to a handle a rule's consequence created and the shell never saw, so such a fact is
 * listed like any other rather than silently omitted.
 *
 * <p>An argument containing {@code (} is a constraint pattern, resolved through the same
 * single-addressable-pattern machinery {@code /delete} and {@code /update} use -
 * {@link PatternAddress}, moved onto the SPI. Anything else is a bare type
 * name, filtering the listing if it resolves and named as unknown if it does not.
 */
final class FactsCommand implements ShellCommand {

    private final Engine engine;
    private final FactHandleRegistry factHandleRegistry;
    // A Supplier, never the RuleBase itself - a rule base captured at construction is the one
    // /reset would have thrown away. Needed only for PatternAddress.resolve, which takes the
    // RuleBase itself and resolves its session inline.
    private final Supplier<RuleBase> ruleBaseSupplier;
    private final Supplier<RuleBase.Preamble> preambleSupplier;
    private final Supplier<Boolean> hasLocalContent;
    private final Waits waits;

    FactsCommand(Shell shell) {
        this.engine = shell.engine();
        this.factHandleRegistry = shell.factHandleRegistry();
        this.ruleBaseSupplier = shell::ruleBase;
        this.preambleSupplier = shell::rulePreamble;
        this.hasLocalContent = shell::hasLocalContent;
        this.waits = Waits.of(shell);
    }

    @Override
    public String name() {
        return "facts";
    }

    @Override
    public String syntax() {
        return "/facts [--wait <duration|forever>] [--after=<op>|--before=<op>] [--limit <n>] [--max-facts <n>] "
                + "[<TypeName> | $N]";
    }

    @Override
    public String help() {
        return "List working memory, filtered to one type, or inspect one fact by id in full.";
    }

    @Override
    public String topic() {
        return "Working Memory";
    }

    @Override
    public String example() {
        return "/facts $1";
    }

    @Override
    public Set<Primitive> requires() {
        return Set.of(Primitive.TYPES, Primitive.FACTS, Primitive.FACT);
    }

    @Override
    public boolean reducedWithoutLocalContent() {
        return true;
    }

    @Override
    public Outcome execute(String arguments) {
        WaitFlag.Stripped waited = WaitFlag.strip(arguments.strip());
        if (waited.error() != null) {
            return new Outcome.NoOp(waited.error());
        }
        BoundaryFlag.Stripped boundaryStripped = BoundaryFlag.strip(waited.remaining());
        if (boundaryStripped.error() != null) {
            return new Outcome.NoOp(boundaryStripped.error());
        }
        CountFlag.Stripped limited = CountFlag.LIMIT.strip(boundaryStripped.remaining());
        if (limited.error() != null) {
            return new Outcome.NoOp(limited.error());
        }
        Integer limit = limited.count();
        CountFlag.Stripped budgeted = CountFlag.MAX_FACTS.strip(limited.remaining());
        if (budgeted.error() != null) {
            return new Outcome.NoOp(budgeted.error());
        }
        // A limit reads at most its own count whatever the budget, so with one there is nothing
        // to raise.
        Integer maxFacts = limit == null ? budgeted.count() : null;
        String remaining = budgeted.remaining();
        Waits.Resolution resolution = waits.resolve(waited.waitValue());
        if (resolution instanceof Waits.Refused(String reason)) {
            return new Outcome.NoOp(reason);
        }
        Duration deadline = ((Waits.Bound) resolution).deadline();

        if (maxFacts != null) {
            ReadBudget.set(maxFacts);
        }
        try {
            if (boundaryStripped.boundary() != null) {
                return atBoundary(boundaryStripped.boundary(), deadline, remaining, limit);
            }
            return waits.applying(deadline, () -> dispatch(remaining, limit));
        } finally {
            // A raise is for this one command; left set, it would apply to the next.
            ReadBudget.clear();
        }
    }

    /**
     * The single-action form of the boundary trigger - the same feature as a watch block, with a
     * list of one. Reuses {@link Waits#applying} for its existing
     * announcement ("waiting up to…"/"waiting…"), even though {@link Engine#await}'s own deadline
     * is passed explicitly rather than read back off the ambient {@code WaitDeadline} - the
     * announcement is the only thing this borrows from it here.
     */
    private Outcome atBoundary(OperationBoundary boundary, @Nullable Duration deadline, String remaining,
            @Nullable Integer limit) {
        if (!engine.supports(Primitive.AWAIT)) {
            return new Outcome.NoOp("this attachment does not support waiting for an operation boundary");
        }
        if (deadline == null) {
            // The reasoning behind refusing an unbounded wait, one level up: a script's implicit default leaves an
            // ordinary command's own connector bound untouched, but an operation-boundary wait
            // has no such fallback to leave untouched - the author has to say how long they mean.
            return new Outcome.NoOp("an operation-boundary wait needs an explicit --wait in a script - "
                    + "there is no default bound to fall back to");
        }
        Duration bound = deadline;
        return waits.applying(deadline, () -> {
            AwaitResult result = engine.await(boundary, bound);
            if (result == AwaitResult.NOT_TRIGGERED) {
                return new Outcome.NoOp("not triggered - " + BoundaryFlag.describe(boundary) + " did not happen");
            }
            try {
                return dispatch(remaining, limit);
            } finally {
                engine.resume();
            }
        });
    }

    private Outcome dispatch(String trimmed, @Nullable Integer limit) {
        if (trimmed.isEmpty()) {
            return listAll(null, limit);
        }
        if (trimmed.startsWith("$")) {
            return limit != null ? limitDoesNotApply("a fact read by its id") : inspect(trimmed);
        }
        if (trimmed.contains("(")) {
            if (limit != null) {
                // An attached session filters a pattern after reading the facts it is narrowed to,
                // so a limit here could only cut the answer down, never the read.
                return limitDoesNotApply("a pattern");
            }
            return hasLocalContent.get() ? listByPattern(trimmed) : listByReducedPattern(trimmed);
        }
        // A declared type is not the only kind of fact working memory can hold: /insert takes
        // any Java expression, and the listing above filters by a fact's runtime simple name
        // rather than by whether the type resolves. Refusing on the declared-type list alone
        // said a type was unknown while the listing had just printed a fact of exactly that
        // name, so the live facts are checked too, against the same value the listing compares.
        // The listing itself is that check: an attached session pauses the service for every
        // read, so asking first whether the type is live would pay for two reads to answer one.
        Outcome listing = listAll(trimmed, limit);
        boolean declared = engine.types().stream().anyMatch(type -> type.name().equals(trimmed));
        if (!declared && listing instanceof Outcome.FactsListed listed && listed.rows().isEmpty()) {
            return new Outcome.NoOp("unknown type '" + trimmed + "'");
        }
        return listing;
    }

    private static Outcome limitDoesNotApply(String what) {
        return new Outcome.NoOp("--limit applies to a listing of every fact or of one type, not to " + what);
    }

    /**
     * The same single-addressable-pattern resolution {@code /delete} and {@code /update} use,
     * with one difference: this always acts on every match. A read-only listing has no
     * "ambiguous, refuse and ask for --all" concept, so that resolution can never be produced
     * through this call.
     */
    private Outcome listByPattern(String pattern) {
        PatternAddress.Resolution resolution = PatternAddress.resolve(ruleBaseSupplier.get(),
                preambleSupplier, factHandleRegistry, pattern, true,
                "/facts's argument");
        return switch (resolution) {
            case PatternAddress.Resolution.NoMatches ignored -> new Outcome.FactsListed(List.of());
            case PatternAddress.Resolution.Invalid(var message) -> FactAddressing.invalid(message, pattern);
            case PatternAddress.Resolution.Resolved(var entries) -> new Outcome.FactsListed(entries.stream()
                    .map(FactHandleRegistry.Entry::id)
                    .flatMap(id -> snapshotOf(id).stream())
                    .map(FactsCommand::toFactRow)
                    .toList());
            case PatternAddress.Resolution.Ambiguous ignored -> throw new IllegalStateException(
                    "PatternAddress.Ambiguous is unreachable: /facts always resolves with all=true");
        };
    }

    /**
     * With no local rule base to build a transient query against, the pattern is filtered here, over
     * {@link Engine#facts}'s own enumeration - one type, {@code AND}-only field constraints, no
     * joins, no {@code eval}, no bound variables, this shell's own coercion
     * ({@link ReducedPatternFilter}). The answer says so, naming what the filter cannot do
     * - never silently indistinguishable from the full-DRL
     * answer {@link #listByPattern} gives when local content exists.
     */
    private Outcome listByReducedPattern(String pattern) {
        // all=true, for listByPattern's own reason: a listing has no "ambiguous, ask for --all"
        // concept, so it always acts on every match and Ambiguous is unreachable from here.
        ReducedPatternAddress.Resolution resolution = ReducedPatternAddress.resolve(engine, pattern, true);
        return switch (resolution) {
            case ReducedPatternAddress.Resolution.Invalid(var message) ->
                    FactAddressing.invalid(message, pattern);
            case ReducedPatternAddress.Resolution.NoMatches ignored ->
                    new Outcome.FactsListed(List.of(), ReducedPatternAddress.NOTE);
            case ReducedPatternAddress.Resolution.Resolved(var matches) -> new Outcome.FactsListed(
                    matches.stream().map(FactsCommand::toFactRow).toList(),
                    ReducedPatternAddress.NOTE);
            case ReducedPatternAddress.Resolution.Ambiguous ignored -> throw new IllegalStateException(
                    "ReducedPatternAddress.Ambiguous is unreachable: /facts always resolves with all=true");
        };
    }

    private Outcome listAll(@Nullable String typeFilter, @Nullable Integer limit) {
        if (limit == null) {
            return new Outcome.FactsListed(engine.facts(typeFilter).stream().map(FactsCommand::toFactRow).toList());
        }
        LimitedFacts limited = engine.facts(typeFilter, limit);
        return new Outcome.FactsListed(limited.facts().stream().map(FactsCommand::toFactRow).toList(), null,
                limited.notListed());
    }

    private Outcome inspect(String token) {
        Optional<Integer> id = parseHandleId(token);
        Optional<FactSnapshot> snapshot = id.flatMap(this::snapshotOf);
        if (snapshot.isEmpty()) {
            return new Outcome.NoOp("no such fact " + token);
        }
        List<Outcome.FactField> fields = snapshot.get().fields().stream()
                .map(field -> new Outcome.FactField(field.name(), field.declaredType(), field.renderedValue()))
                .toList();
        return new Outcome.FactInspected(snapshot.get().ref().id(), snapshot.get().typeName(), fields);
    }

    /**
     * {@code $N}'s numeric suffix, resolved with the generation <em>this id</em> was minted
     * under, deliberately: reading {@code engine.engineGeneration()} fresh here would
     * always match today's generation by construction, and a stale reference could never be
     * told apart from an ordinary unknown one. A live,
     * just-matched id (the pattern path this method also serves) is always tagged with the
     * current generation anyway, so this is never a behavior change for it.
     */
    private Optional<FactSnapshot> snapshotOf(int id) {
        long generation = factHandleRegistry.generationOf("$" + id).orElse(engine.engineGeneration().orElse(0));
        return engine.fact(new FactRef(id, generation));
    }

    private static Optional<Integer> parseHandleId(String token) {
        try {
            return Optional.of(Integer.parseInt(token.substring(1)));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    private static Outcome.FactRow toFactRow(FactSnapshot snapshot) {
        List<Outcome.FieldValue> fields = snapshot.fields().stream()
                .map(field -> new Outcome.FieldValue(field.name(), field.renderedValue()))
                .toList();
        return new Outcome.FactRow(snapshot.ref().id(), snapshot.typeName(), fields);
    }
}
