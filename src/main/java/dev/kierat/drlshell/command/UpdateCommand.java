package dev.kierat.drlshell.command;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

import org.kie.api.runtime.KieSession;
import org.kie.api.runtime.rule.FactHandle;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.PatternAddress;
import dev.kierat.drlshell.Shell;
import dev.kierat.drlshell.definitions.PreambleBuilder;
import dev.kierat.drlshell.engine.RuleBase;
import dev.kierat.drlshell.memory.FactCodec;
import dev.kierat.drlshell.memory.FactConstructionResult;
import dev.kierat.drlshell.memory.FactHandleRegistry;

/**
 * {@code /update $N <value> | <pattern> <value> | --all <pattern> <value>}: replaces the object
 * behind an existing handle, so the engine sees a genuine modification rather than a retraction
 * and a re-insertion. The handle and its id are unaffected, because the engine's update
 * preserves handle identity, so a single-target update never touches the fact-handle registry.
 *
 * <p>A pattern is resolved to entries elsewhere; this class never resolves one itself. One
 * match runs through the same single-target path an explicit id uses. Under {@code --all},
 * every match is updated unconditionally - no per-fact no-op skip, since {@code --all} is a bulk
 * instruction rather than the single deliberate edit the no-op guard protects.
 *
 * <p>A pattern and its value are both call-shaped and sit adjacent, so the boundary between
 * them is found by scanning for the end of the leading call shape.
 *
 * <p>Every read - resolving the target, constructing the new value, both guards - happens before
 * any mutation, so a rejection at any point leaves the session exactly as it was.
 *
 * <p>Two mandatory guards: a type-changing update is refused outright, because the engine does
 * not refuse one; and for a single target, an update equal to the current value, compared field
 * by field, is a no-op that never notifies the engine.
 */
final class UpdateCommand implements ShellCommand {

    private final FactHandleRegistry factHandleRegistry;
    private final FactCodec factCodec;
    // A Supplier, never the KieSession itself. A session captured at construction would go on
    // being addressed after the live one is replaced - silently, because a discarded session
    // that has not been disposed still accepts every call.
    private final Supplier<KieSession> sessionSupplier;
    // A Supplier, never the RuleBase itself - a rule base captured at construction would be the
    // one /reset had thrown away.
    private final Supplier<RuleBase> ruleBaseSupplier;
    private final Supplier<PreambleBuilder.Preamble> preambleSupplier;

    UpdateCommand(Shell shell) {
        this.factHandleRegistry = shell.factHandleRegistry();
        this.factCodec = shell.factCodec();
        this.sessionSupplier = shell::session;
        this.ruleBaseSupplier = shell::ruleBase;
        this.preambleSupplier = shell::rulePreamble;
    }

    @Override
    public String name() {
        return "update";
    }

    @Override
    public String syntax() {
        return "/update <$id> <value> | <pattern> <value> | --all <pattern> <value>";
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
    public Outcome execute(String arguments) {
        String trimmed = arguments.strip();
        if (trimmed.startsWith("--all")) {
            return updateByPattern(trimmed.substring("--all".length()).strip(), true);
        }
        if (trimmed.startsWith("$")) {
            return updateByHandle(trimmed);
        }
        if (trimmed.contains("(")) {
            return updateByPattern(trimmed, false);
        }
        return new Outcome.NoOp("/update requires a handle id or pattern, and a value");
    }

    private Outcome updateByHandle(String trimmed) {
        String[] tokens = trimmed.split("\\s+", 2);
        if (tokens.length < 2 || tokens[0].isEmpty()) {
            return new Outcome.NoOp("/update requires a handle id and a value");
        }
        String token = tokens[0];
        String valueText = tokens[1];

        Optional<FactHandle> handleOpt = factHandleRegistry.resolve(token);
        if (handleOpt.isEmpty() || !isLive(handleOpt.get())) {
            return Outcome.Rejected.of("the handle " + token + " is unknown or has been retracted", valueText);
        }
        int handleId = Integer.parseInt(token.substring(1));
        return updateOne(handleId, handleOpt.get(), valueText);
    }

    private Outcome updateByPattern(String rest, boolean all) {
        int boundary = FactCodec.leadingCallShapeEnd(rest);
        String pattern = boundary < 0 ? rest : rest.substring(0, boundary);
        String valueText = boundary < 0 ? "" : rest.substring(boundary).strip();
        if (boundary < 0 || valueText.isEmpty()) {
            return new Outcome.NoOp("/update requires a pattern and a value");
        }

        PatternAddress.Resolution resolution = PatternAddress.resolve(
                ruleBase(), preambleSupplier, factHandleRegistry, session(), pattern, all,
                "/update's pattern argument");
        return switch (resolution) {
            case PatternAddress.Resolution.NoMatches ignored -> FactAddressing.noMatches(pattern);
            case PatternAddress.Resolution.Ambiguous(var matchingIds) ->
                    FactAddressing.ambiguous(pattern, matchingIds);
            case PatternAddress.Resolution.Invalid(var message) -> FactAddressing.invalid(message, pattern);
            case PatternAddress.Resolution.Resolved(var entries) -> all
                    ? updateAllOf(entries, valueText)
                    : updateOne(entries.get(0).id(), entries.get(0).handle(), valueText);
        };
    }

    /** The single-target path both an explicit id and a one-match pattern share, with both guards. */
    private Outcome updateOne(int handleId, FactHandle handle, String valueText) {
        Object current = session().getObject(handle);

        FactConstructionResult result = factCodec.construct(valueText);
        if (result instanceof FactConstructionResult.Rejected(var message)) {
            return Outcome.Rejected.of(message, valueText);
        }
        Object updated = ((FactConstructionResult.Constructed) result).fact();

        if (!current.getClass().equals(updated.getClass())) {
            return Outcome.Rejected.of("an update may not change a fact's type (found "
                    + current.getClass().getSimpleName() + ", got " + updated.getClass().getSimpleName()
                    + ") - use /delete then /insert instead", valueText);
        }
        if (factCodec.fieldsEqual(current, updated)) {
            return new Outcome.NoOp("$" + handleId + " is unchanged");
        }

        session().update(handle, updated);
        return replaced(handleId, updated);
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
            Object current = session().getObject(entry.handle());
            if (!current.getClass().equals(probeValue.getClass())) {
                return Outcome.Rejected.of("an update may not change a fact's type (found "
                        + current.getClass().getSimpleName() + ", got " + probeValue.getClass().getSimpleName()
                        + ") - use /delete then /insert instead", valueText);
            }
        }

        List<Outcome.FactReplaced> results = new ArrayList<>();
        for (FactHandleRegistry.Entry entry : entries) {
            Object freshValue = ((FactConstructionResult.Constructed) factCodec.construct(valueText)).fact();
            session().update(entry.handle(), freshValue);
            results.add(replaced(entry.id(), freshValue));
        }
        return results.size() == 1 ? results.get(0) : new Outcome.FactReplacedMany(results);
    }

    private Outcome.FactReplaced replaced(int handleId, Object updated) {
        List<Outcome.FieldValue> fields = factCodec.fieldsOf(updated).stream()
                .map(field -> new Outcome.FieldValue(field.name(), field.renderedValue()))
                .toList();
        return new Outcome.FactReplaced(handleId, updated.getClass().getSimpleName(), fields);
    }

    /**
     * Whether the handle still names a live fact - see {@link FactAddressing#isLive} for why the
     * check exists. An unresolved id and a retracted one are both refused as "unknown or has
     * been retracted".
     */
    private boolean isLive(FactHandle handle) {
        return FactAddressing.isLive(session(), handle);
    }

    /** The live session, resolved afresh at every use. */
    private KieSession session() {
        return sessionSupplier.get();
    }

    /** The live rule base, resolved afresh at every use. */
    private RuleBase ruleBase() {
        return ruleBaseSupplier.get();
    }
}
