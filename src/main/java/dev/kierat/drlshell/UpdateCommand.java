package dev.kierat.drlshell;

import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;

import org.kie.api.runtime.KieSession;
import org.kie.api.runtime.rule.FactHandle;

import dev.kierat.drlshell.memory.FactCodec;
import dev.kierat.drlshell.memory.FactConstructionResult;
import dev.kierat.drlshell.memory.FactHandleRegistry;

/**
 * {@code /update $N <value>} (US-17): replaces the object behind an existing handle, so the
 * engine sees a genuine modification rather than a retraction and a re-insertion (D-14). The
 * handle and its id are unaffected — {@code KieSession.update} preserves handle identity —
 * so, unlike {@code DeleteCommand}, this class never touches {@link FactHandleRegistry}.
 *
 * <p>Every read (resolving the handle, constructing the new value, both guards below) happens
 * before the one mutation, {@code session.update} — a rejection at any point leaves the
 * session exactly as it was (P-6), the same ordering discipline {@code InsertCommand} and
 * {@code DeleteCommand} already established.
 *
 * <p>Two mandatory guards (D-14): a type-changing update is refused outright — the engine
 * itself does not refuse one, so this class must — and an update equal to the current value,
 * compared field-by-field via {@link FactCodec#fieldsEqual}, is a no-op that never notifies
 * the engine.
 */
final class UpdateCommand implements ShellCommand {

    private final FactHandleRegistry factHandleRegistry;
    private final FactCodec factCodec;
    private final KieSession session;

    UpdateCommand(FactHandleRegistry factHandleRegistry, FactCodec factCodec, KieSession session) {
        this.factHandleRegistry = factHandleRegistry;
        this.factCodec = factCodec;
        this.session = session;
    }

    @Override
    public String name() {
        return "update";
    }

    @Override
    public String syntax() {
        return "/update <$id> <value>";
    }

    @Override
    public String help() {
        return "Replace a fact's value in full, notifying the engine of the change.";
    }

    @Override
    public Outcome execute(String arguments) {
        String[] tokens = arguments.strip().split("\\s+", 2);
        if (tokens.length < 2 || tokens[0].isEmpty()) {
            return new Outcome.NoOp("/update requires a handle id and a value");
        }
        String token = tokens[0];
        String valueText = tokens[1];

        Optional<FactHandle> handleOpt = factHandleRegistry.resolve(token);
        if (handleOpt.isEmpty()) {
            return rejected("the handle " + token + " is unknown or has been retracted", valueText);
        }
        FactHandle handle = handleOpt.get();
        Object current = session.getObject(handle);

        FactConstructionResult result = factCodec.construct(valueText);
        if ( result instanceof FactConstructionResult.Rejected(String message) ) {
            return rejected(message, valueText);
        }
        Object updated = ((FactConstructionResult.Constructed) result).fact();

        if (!current.getClass().equals(updated.getClass())) {
            return rejected("an update may not change a fact's type (found "
                    + current.getClass().getSimpleName() + ", got " + updated.getClass().getSimpleName()
                    + ") — use /delete then /insert instead", valueText);
        }

        if (factCodec.fieldsEqual(current, updated)) {
            return new Outcome.NoOp(token + " is unchanged");
        }

        session.update(handle, updated);
        List<Outcome.FieldValue> fields = factCodec.fieldsOf(updated).stream()
                .map(field -> new Outcome.FieldValue(field.name(), field.renderedValue()))
                .toList();
        int handleId = Integer.parseInt(token.substring(1));
        return new Outcome.FactReplaced(handleId, updated.getClass().getSimpleName(), fields);
    }

    private static Outcome rejected(String message, String sourceText) {
        return new Outcome.Rejected(List.of(new Outcome.Diagnostic(
                Optional.empty(), message, 1, OptionalInt.empty(), sourceText)));
    }
}
