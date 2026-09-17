package dev.kierat.drlshell.command;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.PatternAddress;
import dev.kierat.drlshell.Shell;
import dev.kierat.drlshell.engine.RuleBase;
import dev.kierat.drlshell.memory.FactCodec;
import dev.kierat.drlshell.memory.FactConstructionResult;
import dev.kierat.drlshell.memory.FactHandleRegistry;
import dev.kierat.drlshell.memory.ValueText;
import dev.kierat.drlshell.spi.Engine;
import dev.kierat.drlshell.spi.EngineRefusedException;
import dev.kierat.drlshell.spi.FactRef;
import dev.kierat.drlshell.spi.FactSnapshot;
import dev.kierat.drlshell.spi.Primitive;

/**
 * {@code /update [--force] $N <value> | <pattern> <value> | --all <pattern> <value>}: replaces
 * the object behind an existing handle, so the engine sees a genuine modification rather than a
 * retraction and a re-insertion. The handle and its id are unaffected, because the engine's
 * update preserves handle identity, so a single-target update never touches the fact-handle
 * registry.
 *
 * <p>A pattern is resolved to entries elsewhere ({@link PatternAddress}, flipped to the SPI in
 * M16's own T-9). One match runs through the same single-target path an explicit id uses. Under
 * {@code --all}, every match is updated unconditionally - no per-fact no-op skip, since
 * {@code --all} is a bulk
 * instruction rather than the single deliberate edit the no-op guard protects. {@link
 * Engine#update} always applies that guard, so the bulk path keeps reading {@link FactCodec}/
 * {@code RuleBase.session()} directly rather than through it - a bespoke bulk operation with
 * different semantics from the primitive, the same reasoning {@code DeleteCommand}'s bare
 * {@code --all} already applies to {@link FactHandleRegistry}.
 *
 * <p>A pattern and its value are both call-shaped and sit adjacent, so the boundary between
 * them is found by scanning for the end of the leading call shape.
 *
 * <p>Every read - resolving the target, constructing the new value, both guards - happens before
 * any mutation, so a rejection at any point leaves the session exactly as it was. {@code
 * US-56}'s own confirmation is one more such read: every branch previews the current value(s)
 * before deciding, through {@link ConfirmationGate#shouldAsk}, whether to run now or park the
 * preview behind a "yes"/"no" question - {@code /update} has no reason of its own to ask beyond
 * the standing policy.
 *
 * <p>Two mandatory guards, both enforced by {@link Engine#update} for the single-target path: a
 * type-changing update is refused outright, because the engine does not refuse one; and an
 * update equal to the current value, compared field by field, is a no-op that never notifies the
 * engine.
 */
final class UpdateCommand implements ShellCommand {

    private final Engine engine;
    private final FactCodec factCodec;
    private final FactHandleRegistry factHandleRegistry;
    // A Supplier, never the RuleBase itself - a rule base captured at construction would be the
    // one /reset had thrown away. Needed for --all's own direct session access, and for
    // PatternAddress.resolve, which takes the RuleBase itself and resolves its session inline.
    private final Supplier<RuleBase> ruleBaseSupplier;
    private final Supplier<RuleBase.Preamble> preambleSupplier;
    // US-56: the one decision point (ConfirmationGate) reads these two, never Settings directly.
    private final Supplier<Boolean> hasLocalContent;
    // US-57: the shared plumbing around ConfirmationGate, replacing this command's own copy.
    private final Confirmations confirmations;
    private final Waits waits;

    UpdateCommand(Shell shell) {
        this.engine = shell.engine();
        this.factCodec = shell.factCodec();
        this.factHandleRegistry = shell.factHandleRegistry();
        this.ruleBaseSupplier = shell::ruleBase;
        this.preambleSupplier = shell::rulePreamble;
        this.hasLocalContent = shell::hasLocalContent;
        this.confirmations = Confirmations.of(shell);
        this.waits = Waits.of(shell);
    }

    @Override
    public String name() {
        return "update";
    }

    @Override
    public String syntax() {
        return "/update [--force] [--wait <duration|forever>] <$id> <value> | <pattern> <value> "
                + "| --all <pattern> <value>";
    }

    @Override
    public String help() {
        return "Replace a fact's value in full, by handle id or pattern, notifying the engine of the change.";
    }

    @Override
    public String topic() {
        return "Working Memory";
    }

    @Override
    public String example() {
        return "/update $1 Person(name = \"Ann\", age = 31)";
    }

    @Override
    public Set<Primitive> requires() {
        return Set.of(Primitive.UPDATE);
    }

    /**
     * {@code US-43}'s third state ({@code Y1}, post-M19 review), for {@code DeleteCommand}'s own
     * reason: {@code $N} is exact against an attachment, {@code <pattern>} is matched by this
     * shell rather than by the engine.
     */
    @Override
    public boolean reducedWithoutLocalContent() {
        return true;
    }

    @Override
    public Outcome execute(String arguments) {
        ForceFlag.Stripped stripped = ForceFlag.strip(arguments.strip());
        boolean force = stripped.forced();
        WaitFlag.Stripped waited = WaitFlag.strip(stripped.remaining());
        if (waited.error().isPresent()) {
            return new Outcome.NoOp(waited.error().get());
        }
        Waits.Resolution resolution = waits.resolve(waited.waitValue());
        if (resolution instanceof Waits.Refused(String reason)) {
            return new Outcome.NoOp(reason);
        }
        return waits.applying(((Waits.Bound) resolution).deadline(), () -> dispatch(waited.remaining(), force));
    }

    private Outcome dispatch(String trimmed, boolean force) {
        if (trimmed.startsWith("--all")) {
            return updateByPattern(trimmed.substring("--all".length()).strip(), true, force);
        }
        if (trimmed.startsWith("$")) {
            return updateByHandle(trimmed, force);
        }
        if (trimmed.contains("(")) {
            return updateByPattern(trimmed, false, force);
        }
        return new Outcome.NoOp("/update requires a handle id or pattern, and a value");
    }

    private Outcome updateByHandle(String trimmed, boolean force) {
        String[] tokens = trimmed.split("\\s+", 2);
        if (tokens.length < 2 || tokens[0].isEmpty()) {
            return new Outcome.NoOp("/update requires a handle id and a value");
        }
        String token = tokens[0];
        String valueText = tokens[1];

        Optional<Integer> handleId = parseHandleId(token);
        if (handleId.isEmpty()) {
            return Outcome.Rejected.of("the handle " + token + " is unknown or has been retracted", valueText);
        }
        return confirmUpdateOne(handleId.get(), valueText, force);
    }

    private Outcome updateByPattern(String rest, boolean all, boolean force) {
        int boundary = ValueText.leadingCallShapeEnd(rest);
        String pattern = boundary < 0 ? rest : rest.substring(0, boundary);
        String valueText = boundary < 0 ? "" : rest.substring(boundary).strip();
        if (boundary < 0 || valueText.isEmpty()) {
            return new Outcome.NoOp("/update requires a pattern and a value");
        }

        if (!hasLocalContent.get()) {
            return updateByReducedPattern(pattern, valueText, all, force);
        }
        PatternAddress.Resolution resolution = PatternAddress.resolve(ruleBaseSupplier.get(),
                preambleSupplier, factHandleRegistry, pattern, all,
                "/update's pattern argument");
        return switch (resolution) {
            case PatternAddress.Resolution.NoMatches ignored -> FactAddressing.noMatches(pattern);
            case PatternAddress.Resolution.Ambiguous(var matchingIds) ->
                    FactAddressing.ambiguous(pattern, matchingIds);
            case PatternAddress.Resolution.Invalid(var message) -> FactAddressing.invalid(message, pattern);
            case PatternAddress.Resolution.Resolved(var entries) -> all
                    ? confirmUpdateAllOf(entries, valueText, force)
                    : confirmUpdateOne(entries.get(0).id(), valueText, force);
        };
    }

    /**
     * {@code US-43}'s third state for {@code /update}, added by the post-M19 review ({@code Y1}),
     * exactly as {@code DeleteCommand.deleteByReducedPattern} is: with no local rule base to
     * build a transient query against, the pattern is matched here over {@link Engine#facts}'s
     * own enumeration ({@link ReducedPatternAddress}), and every replacement then goes through
     * {@link Engine#update} - which constructs the new value against the attachment's own
     * classes, since that is the SPI's own contract and the only thing this side could honour.
     * No local type guard here for the same reason: {@link Engine#update} enforces it, and this
     * shell has no class to compare against.
     */
    private Outcome updateByReducedPattern(String pattern, String valueText, boolean all, boolean force) {
        ReducedPatternAddress.Resolution resolution = ReducedPatternAddress.resolve(engine, pattern, all);
        return switch (resolution) {
            case ReducedPatternAddress.Resolution.NoMatches ignored -> FactAddressing.noMatches(pattern);
            case ReducedPatternAddress.Resolution.Ambiguous(var matchingIds) ->
                    FactAddressing.ambiguous(pattern, matchingIds);
            case ReducedPatternAddress.Resolution.Invalid(var message) ->
                    FactAddressing.invalid(message, pattern);
            case ReducedPatternAddress.Resolution.Resolved(var matches) -> maybeAsk(force,
                    matches.stream().map(UpdateCommand::rowOf).toList(),
                    () -> updateReduced(matches, valueText));
        };
    }

    private Outcome updateReduced(List<FactSnapshot> matches, String valueText) {
        try {
            List<Outcome.FactReplaced> results = new ArrayList<>();
            for (FactSnapshot match : matches) {
                engine.update(match.ref(), valueText)
                        .map(this::replaced)
                        .ifPresent(results::add);
            }
            Optional<String> note = Optional.of(ReducedPatternAddress.NOTE);
            if (results.isEmpty()) {
                // Every match answered "unchanged" - the same no-op /update $N reports, since
                // Engine#update's own contract makes an equal value indistinguishable from one.
                return new Outcome.NoOp(matches.size() == 1
                        ? "$" + matches.getFirst().ref().id() + " is unchanged"
                        : "every matched fact is unchanged");
            }
            return results.size() == 1
                    ? results.getFirst().withReducedNote(note)
                    : new Outcome.FactReplacedMany(results, note);
        } catch (EngineRefusedException e) {
            return Outcome.Rejected.of(e.getMessage(), valueText);
        }
    }

    /** The single-target path both an explicit id and a one-match pattern share, previewed before it asks. */
    private Outcome confirmUpdateOne(int handleId, String valueText, boolean force) {
        long generation = factHandleRegistry.generationOf("$" + handleId).orElse(engine.engineGeneration().orElse(0));
        List<Outcome.FactRow> rows = engine.fact(new FactRef(handleId, generation))
                .map(snapshot -> List.of(rowOf(snapshot)))
                .orElseGet(List::of);
        return maybeAsk(force, rows, () -> updateOne(handleId, valueText));
    }

    /** The single-target path both an explicit id and a one-match pattern share, with both guards. */
    private Outcome updateOne(int handleId, String valueText) {
        // T-10: handleId's own minting generation, never engine.engineGeneration() read fresh -
        // see FactsCommand.snapshotOf's identical fix for why.
        long generation = factHandleRegistry.generationOf("$" + handleId).orElse(engine.engineGeneration().orElse(0));
        try {
            Optional<FactSnapshot> result = engine.update(new FactRef(handleId, generation), valueText);
            return result.<Outcome>map(this::replaced)
                    .orElseGet(() -> new Outcome.NoOp("$" + handleId + " is unchanged"));
        } catch (EngineRefusedException e) {
            return Outcome.Rejected.of(e.getMessage(), valueText);
        }
    }

    private Outcome confirmUpdateAllOf(List<FactHandleRegistry.Entry> entries, String valueText, boolean force) {
        List<Outcome.FactRow> rows = new ArrayList<>();
        for (FactHandleRegistry.Entry entry : entries) {
            Object current = ruleBaseSupplier.get().session().getObject(entry.handle());
            if (current != null) {
                rows.add(new Outcome.FactRow(entry.id(), current.getClass().getSimpleName(), fieldValuesOf(current)));
            }
        }
        return maybeAsk(force, rows, () -> updateAllOf(entries, valueText));
    }

    /**
     * Every matched fact is updated unconditionally, with no per-fact no-op skip.
     *
     * <p>The type guard runs against <em>every</em> entry's current class, before any mutation.
     * The pattern is not guaranteed to name one declared type - {@code Object()} matches every
     * type, and a pattern with no equality constraint on a discriminating field can match a mix
     * - so the first match's class is not necessarily every match's class. Checking only the
     * first let a heterogeneous {@code --all} silently coerce a later match into the new value's
     * type.
     *
     * <p>A fresh instance is constructed per entry rather than one shared across every update:
     * the engine ties exactly one live object to one handle, so reusing an instance across
     * handles would let two handles reference the same object.
     */
    private Outcome updateAllOf(List<FactHandleRegistry.Entry> entries, String valueText) {
        FactConstructionResult probe = factCodec.construct(valueText);
        if (probe instanceof FactConstructionResult.Rejected(var message)) {
            return Outcome.Rejected.of(message, valueText);
        }
        Object probeValue = ((FactConstructionResult.Constructed) probe).fact();

        for (FactHandleRegistry.Entry entry : entries) {
            Object current = ruleBaseSupplier.get().session().getObject(entry.handle());
            if (!current.getClass().equals(probeValue.getClass())) {
                return Outcome.Rejected.of("an update may not change a fact's type (found "
                        + current.getClass().getSimpleName() + ", got " + probeValue.getClass().getSimpleName()
                        + ") - use /delete then /insert instead", valueText);
            }
        }

        List<Outcome.FactReplaced> results = new ArrayList<>();
        for (FactHandleRegistry.Entry entry : entries) {
            Object freshValue = ((FactConstructionResult.Constructed) factCodec.construct(valueText)).fact();
            ruleBaseSupplier.get().session().update(entry.handle(), freshValue);
            results.add(replacedFromLive(entry.id(), freshValue));
        }
        return results.size() == 1 ? results.get(0) : new Outcome.FactReplacedMany(results);
    }

    /**
     * {@code US-56}'s {@code d-ask-where}: {@code /update} has no reason of its own to ask - only
     * the standing policy can - so {@code ownReason} is always {@code false} here, unlike
     * {@code DropCommand}'s live-facts case.
     */
    private Outcome maybeAsk(boolean force, List<Outcome.FactRow> rows, Supplier<Outcome> commit) {
        return confirmations.maybeAsk(force, false, updateAction(rows.size()), rows, commit);
    }

    private static String updateAction(int count) {
        return "update " + count + " fact" + (count == 1 ? "" : "s");
    }

    private Outcome.FactReplaced replaced(FactSnapshot snapshot) {
        return new Outcome.FactReplaced(snapshot.ref().id(), snapshot.typeName(), fieldsOf(snapshot));
    }

    private Outcome.FactReplaced replacedFromLive(int handleId, Object updated) {
        return new Outcome.FactReplaced(handleId, updated.getClass().getSimpleName(), fieldValuesOf(updated));
    }

    private static Outcome.FactRow rowOf(FactSnapshot snapshot) {
        return new Outcome.FactRow(snapshot.ref().id(), snapshot.typeName(), fieldsOf(snapshot));
    }

    private static List<Outcome.FieldValue> fieldsOf(FactSnapshot snapshot) {
        return snapshot.fields().stream()
                .map(field -> new Outcome.FieldValue(field.name(), field.renderedValue()))
                .toList();
    }

    private List<Outcome.FieldValue> fieldValuesOf(Object updated) {
        return factCodec.fieldsOf(updated).stream()
                .map(field -> new Outcome.FieldValue(field.name(), field.renderedValue()))
                .toList();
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
