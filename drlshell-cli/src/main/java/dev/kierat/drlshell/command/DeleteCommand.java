package dev.kierat.drlshell.command;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.PatternAddress;
import dev.kierat.drlshell.Shell;
import dev.kierat.drlshell.engine.RuleBase;
import dev.kierat.drlshell.memory.FactHandleRegistry;
import dev.kierat.drlshell.spi.Engine;
import dev.kierat.drlshell.spi.FactRef;
import dev.kierat.drlshell.spi.FactSnapshot;
import dev.kierat.drlshell.spi.Primitive;

/**
 * {@code /delete $N [$M ...] | <pattern> | --all [<pattern>]}: the one command that removes an
 * entry from the fact-handle registry rather than only ever adding one.
 *
 * <p>A multi-id delete resolves every token first, read-only, and retracts nothing until every
 * one resolves: one unknown handle among several rejects the whole command and retracts none of
 * the others. A repeated id is de-duplicated in first-occurrence order rather than processed
 * twice.
 *
 * <p>A pattern is resolved to entries elsewhere ({@link PatternAddress}, flipped to the SPI in
 * M16's own T-9), and the resulting entries run through the same retraction path an explicit id
 * uses. Zero matches is a warning; more than one match without {@code --all} refuses the whole
 * command and lists the matching ids.
 *
 * <p>Each fact's fields are read <em>before</em> the delete: a handle's object cannot be read
 * back once retracted. {@code --all}, alone or scoped to a pattern, reports only the count, and
 * never touches a definition.
 *
 * <p>Bare {@code --all} keeps reading {@link FactHandleRegistry} directly rather than through
 * {@link Engine#facts}: it releases <em>every</em> id, dead or alive, so a stale mapping never
 * accumulates - {@link Engine#facts} only ever reports the live ones, which would leave a dead
 * entry's id in the registry forever (harmless today, since ids are never reused either way, but
 * not the identical operation). {@code RuleBase.session()} is reached inline for it, so no
 * {@code KieSession}/{@code FactHandle} type is ever named in this file.
 */
final class DeleteCommand implements ShellCommand {

    private final Engine engine;
    private final FactHandleRegistry factHandleRegistry;
    // A Supplier, never the RuleBase itself - a rule base captured at construction is the one
    // /reset would have thrown away. Needed for bare --all's own direct session access, and for
    // PatternAddress.resolve, which takes the RuleBase itself and resolves its session inline.
    private final Supplier<RuleBase> ruleBaseSupplier;
    private final Supplier<RuleBase.Preamble> preambleSupplier;

    DeleteCommand(Shell shell) {
        this.engine = shell.engine();
        this.factHandleRegistry = shell.factHandleRegistry();
        this.ruleBaseSupplier = shell::ruleBase;
        this.preambleSupplier = shell::rulePreamble;
    }

    @Override
    public String name() {
        return "delete";
    }

    @Override
    public String syntax() {
        return "/delete <$id> [<$id> ...] | <pattern> | --all [<pattern>]";
    }

    @Override
    public String help() {
        return "Retract one or more facts by handle id or pattern, or every fact, from working memory.";
    }

    @Override
    public String topic() {
        return "Working Memory";
    }

    @Override
    public String example() {
        return "/delete $2";
    }

    @Override
    public Set<Primitive> requires() {
        return Set.of(Primitive.FACT, Primitive.DELETE);
    }

    @Override
    public Outcome execute(String arguments) {
        String trimmed = arguments.strip();
        if (trimmed.isEmpty()) {
            return new Outcome.NoOp("/delete requires at least one handle id, a pattern, or --all");
        }
        if (trimmed.startsWith("--all")) {
            String rest = trimmed.substring("--all".length()).strip();
            return rest.isEmpty() ? deleteAll() : deleteByPattern(rest, true);
        }
        if (trimmed.contains("(")) {
            return deleteByPattern(trimmed, false);
        }

        List<String> tokens = new ArrayList<>(new LinkedHashSet<>(List.of(trimmed.split("\\s+"))));
        List<FactSnapshot> snapshots = new ArrayList<>();
        List<String> unresolved = new ArrayList<>();
        // T-10: each token's own minting generation, never engine.engineGeneration() read fresh
        // here - see FactsCommand.snapshotOf's identical fix for why.
        for (String token : tokens) {
            Optional<FactSnapshot> snapshot = parseHandleId(token).flatMap(id -> engine.fact(
                    new FactRef(id, factHandleRegistry.generationOf("$" + id).orElse(engine.engineGeneration().orElse(0)))));
            if (snapshot.isEmpty()) {
                unresolved.add(token);
            } else {
                snapshots.add(snapshot.get());
            }
        }
        if (!unresolved.isEmpty()) {
            // Nothing below this point has run yet - no handle deleted, no id released - so
            // returning here leaves the session exactly as it was.
            return Outcome.Rejected.of("these handles are unknown or have been retracted: "
                    + String.join(", ", unresolved), trimmed);
        }

        List<Outcome.Retracted> retracted = snapshots.stream().map(this::retractOne).toList();
        return retracted.size() == 1 ? retracted.getFirst() : new Outcome.RetractedMany(retracted);
    }

    private Outcome deleteByPattern(String pattern, boolean all) {
        PatternAddress.Resolution resolution = PatternAddress.resolve(ruleBaseSupplier.get(),
                preambleSupplier, factHandleRegistry, pattern, all,
                "/delete's argument");
        return switch (resolution) {
            case PatternAddress.Resolution.NoMatches ignored -> FactAddressing.noMatches(pattern);
            case PatternAddress.Resolution.Ambiguous(var matchingIds) ->
                    FactAddressing.ambiguous(pattern, matchingIds);
            case PatternAddress.Resolution.Invalid(var message) -> FactAddressing.invalid(message, pattern);
            case PatternAddress.Resolution.Resolved(var entries) ->
                    all ? retractAllOf(entries) : retractOne(snapshotOf(entries.getFirst().id()));
        };
    }

    private FactSnapshot snapshotOf(int id) {
        long generation = factHandleRegistry.generationOf("$" + id).orElse(engine.engineGeneration().orElse(0));
        // Just resolved through PatternAddress against the same live session, so this always
        // finds it - a defensive IllegalStateException, not a reachable path, if it somehow did not.
        return engine.fact(new FactRef(id, generation))
                .orElseThrow(() -> new IllegalStateException("resolved fact $" + id + " vanished mid-command"));
    }

    private Outcome.Retracted retractOne(FactSnapshot snapshot) {
        List<Outcome.FieldValue> fields = snapshot.fields().stream()
                .map(field -> new Outcome.FieldValue(field.name(), field.renderedValue()))
                .toList();
        engine.delete(snapshot.ref());
        return new Outcome.Retracted(snapshot.ref().id(), snapshot.typeName(), fields);
    }

    /**
     * A pattern-scoped {@code --all} never empties working memory: only what matched is gone,
     * and an unrelated pending activation elsewhere is untouched. So it reports that working
     * memory was <em>not</em> fully cleared, and the pending-work marker is left alone rather
     * than cleared on the strength of a retraction that never claimed to be complete.
     */
    private Outcome retractAllOf(List<FactHandleRegistry.Entry> entries) {
        for (FactHandleRegistry.Entry entry : entries) {
            engine.delete(snapshotOf(entry.id()).ref());
        }
        return new Outcome.AllRetracted(entries.size(), false);
    }

    /**
     * "Working memory is emptied and the number of retracted facts is reported" - where <em>the
     * session</em>, not this registry, is the authority on what working memory holds. Trusting
     * the registry alone gets both halves wrong, in opposite directions:
     *
     * <ul>
     *   <li>A fact a consequence <em>inserted</em> never passed through this registry, so it was
     *       neither deleted nor counted. Working memory was not emptied, and the shell said it
     *       was. Reconciling first closes that.
     *   <li>A fact a consequence <em>retracted</em> leaves its id mapped to a handle that names
     *       nothing, and was counted as though this command had retracted it. The liveness check
     *       closes that.
     * </ul>
     *
     * <p>Every id is released either way: an entry whose fact is already gone has nothing left
     * to name, so keeping it would only preserve the trap the liveness check exists to catch.
     */
    private Outcome deleteAll() {
        factHandleRegistry.reconcile(ruleBaseSupplier.get().session().getFactHandles());
        List<FactHandleRegistry.Entry> entries = factHandleRegistry.releaseAll();
        int retracted = 0;
        for (FactHandleRegistry.Entry entry : entries) {
            if (ruleBaseSupplier.get().session().getObject(entry.handle()) != null) {
                ruleBaseSupplier.get().session().delete(entry.handle());
                retracted++;
            }
        }
        return new Outcome.AllRetracted(retracted);
    }

    private static Optional<Integer> parseHandleId(String token) {
        if (!token.startsWith("$")) {
            return Optional.empty();
        }
        try {
            return Optional.of(Integer.parseInt(token.substring(1)));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }
}
