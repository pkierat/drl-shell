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
 * and a re-insertion. The handle and its id are unaffected - {@code KieSession.update} preserves
 * handle identity - so a single-target update never touches {@link FactHandleRegistry} at all,
 * unlike {@code DeleteCommand}.
 *
 * <p>A pattern reduces to one or more {@link FactHandleRegistry.Entry} through {@link
 * PatternAddress} first - this class never resolves a pattern itself. One match runs through
 * the identical single-target path {@code $N} already uses. More than one match under
 * {@code --all} applies the same construction to every match, unconditionally - no per-fact
 * no-op skip, since {@code --all} is an explicit bulk instruction, not the single deliberate
 * edit the no-op guard below protects. A pattern and its value both being {@code Ident(...)}
 * -shaped and adjacent (e.g. {@code Person(name == "Ann") Person(name = "Ann", age = 31)}) is
 * split via {@link FactCodec#leadingCallShapeEnd}.
 *
 * <p>Every read (resolving the target, constructing the new value, both guards below) happens
 * before any mutation - a rejection at any point leaves the session exactly as it was, the
 * same ordering discipline {@code InsertCommand} and {@code DeleteCommand} already established.
 *
 * <p>Two mandatory guards: a type-changing update is refused outright - the engine itself does
 * not refuse one, so this class must - and, for a single target, an update equal to the
 * current value, compared field-by-field via {@link FactCodec#fieldsEqual}, is a no-op that
 * never notifies the engine.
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
    private final Runnable primeIfSafe;
    private final Supplier<PreambleBuilder.Preamble> preambleSupplier;

    UpdateCommand(Shell shell) {
        this.factHandleRegistry = shell.factHandleRegistry();
        this.factCodec = shell.factCodec();
        this.sessionSupplier = shell::session;
        this.ruleBaseSupplier = shell::ruleBase;
        this.primeIfSafe = shell::primeAgendaIfSafe;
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
            return rejected("the handle " + token + " is unknown or has been retracted", valueText);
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
                ruleBase(), primeIfSafe, preambleSupplier, factHandleRegistry, session(), pattern, all,
                "/update's pattern argument");
        return switch (resolution) {
            case PatternAddress.Resolution.NoMatches ignored ->
                    new Outcome.NoOp("'" + pattern + "' matches 0 facts");
            case PatternAddress.Resolution.Ambiguous(var matchingIds) -> rejected(
                    "'" + pattern + "' matches " + matchingIds.size() + " facts ("
                            + PatternAddress.idsText(matchingIds) + ") - use --all to act on all of them",
                    pattern);
            case PatternAddress.Resolution.Invalid(var message) -> rejected(message, pattern);
            case PatternAddress.Resolution.Resolved(var entries) -> all
                    ? updateAllOf(entries, valueText)
                    : updateOne(entries.get(0).id(), entries.get(0).handle(), valueText);
        };
    }

    /** The single-target path both {@code $N} and a one-match pattern share (both guards, in full). */
    private Outcome updateOne(int handleId, FactHandle handle, String valueText) {
        Object current = session().getObject(handle);

        FactConstructionResult result = factCodec.construct(valueText);
        if (result instanceof FactConstructionResult.Rejected(var message)) {
            return rejected(message, valueText);
        }
        Object updated = ((FactConstructionResult.Constructed) result).fact();

        if (!current.getClass().equals(updated.getClass())) {
            return rejected("an update may not change a fact's type (found "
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
     * {@code --all <pattern> <value>}: every matched fact is updated unconditionally - no
     * per-fact no-op skip. The type guard runs against <em>every</em> entry's current class,
     * before any mutation (post-M8 review S3) - the pattern is not guaranteed to name one
     * declared type ({@code Object()} matches every type, and a pattern with no {@code ==} on
     * a discriminating field can match a mix), so the first match's class is not necessarily
     * every match's class; checking only {@code entries.get(0)} let a heterogeneous {@code
     * --all} silently coerce a later match into the new value's type. A fresh instance is
     * constructed per entry rather than one shared across every {@code session.update} call:
     * {@code KieSession} ties exactly one live object to one handle, so reusing an instance
     * across handles would let two handles reference the same object.
     */
    private Outcome updateAllOf(List<FactHandleRegistry.Entry> entries, String valueText) {
        FactConstructionResult probe = factCodec.construct(valueText);
        if (probe instanceof FactConstructionResult.Rejected(var message)) {
            return rejected(message, valueText);
        }
        Object probeValue = ((FactConstructionResult.Constructed) probe).fact();

        for (FactHandleRegistry.Entry entry : entries) {
            Object current = session().getObject(entry.handle());
            if (!current.getClass().equals(probeValue.getClass())) {
                return rejected("an update may not change a fact's type (found "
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

    private static Outcome rejected(String message, String sourceText) {
        return new Outcome.Rejected(List.of(new Outcome.Diagnostic(
                null, message, 1, null, sourceText)));
    }

    /**
     * Whether {@code handle} still names a live fact. A registry entry can outlive the fact it
     * points at: a rule's own consequence can call {@code delete($p)}, retracting the fact
     * without ever passing through this shell, and {@link FactHandleRegistry} - deliberately
     * session-unaware, and whose {@code reconcile} only ever <em>adds</em> - goes on mapping
     * {@code $n} to a handle {@code KieSession.getObject} now answers {@code null} for.
     *
     * <p>An unresolved id and a retracted one are both refused as "unknown or has been
     * retracted" - the retracted case, left unguarded, reaches {@code FactCodec} with a
     * {@code null} fact and throws a raw {@code NullPointerException} that propagates out of
     * {@code Shell.execute} and terminates the shell, taking the whole session with it.
     */
    private boolean isLive(FactHandle handle) {
        return session().getObject(handle) != null;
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
