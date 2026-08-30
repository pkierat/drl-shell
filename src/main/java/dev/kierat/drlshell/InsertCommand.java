package dev.kierat.drlshell;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.function.Supplier;

import org.kie.api.runtime.KieSession;
import org.kie.api.runtime.rule.FactHandle;

import dev.kierat.drlshell.memory.FactCodec;
import dev.kierat.drlshell.memory.FactConstructionResult;
import dev.kierat.drlshell.memory.FactHandleRegistry;

/**
 * {@code /insert <value>[; <value>]} (US-16): the shell's first real command.
 *
 * <p>Splits the argument list on top-level {@code ;} ({@link FactCodec#splitTopLevel}, the
 * same scanning discipline {@code InputClassifier} applies elsewhere), constructs every value
 * through {@link FactCodec} first, and inserts none of them until every one has succeeded — a
 * rejection anywhere in the list leaves working memory and {@link FactHandleRegistry} exactly
 * as they were, with no fact handle id consumed (P-6). Never calls {@code fireAllRules()}: no
 * rule fires as a result of {@code /insert} alone (US-21's job, not this command's).
 */
final class InsertCommand implements ShellCommand {

    private final FactCodec factCodec;
    private final FactHandleRegistry factHandleRegistry;
    // D-22: a Supplier, never the KieSession itself. A session captured at construction goes on
    // being addressed after the live one is replaced — silently, because a discarded session
    // that has not been disposed still accepts every call (C-21).
    private final Supplier<KieSession> sessionSupplier;

    InsertCommand(FactCodec factCodec, FactHandleRegistry factHandleRegistry, Supplier<KieSession> session) {
        this.factCodec = factCodec;
        this.factHandleRegistry = factHandleRegistry;
        this.sessionSupplier = session;
    }

    @Override
    public String name() {
        return "insert";
    }

    @Override
    public String syntax() {
        return "/insert <value>[; <value>]";
    }

    @Override
    public String help() {
        return "Construct and insert one or more facts into working memory.";
    }

    @Override
    public String topic() {
        return "Working Memory";
    }

    @Override
    public String example() {
        return "/insert Person(name = \"Ann\", age = 30)";
    }

    @Override
    public Outcome execute(String arguments) {
        List<String> valueTexts = FactCodec.splitTopLevel(arguments, ';').stream()
                .map(String::strip)
                .filter(text -> !text.isEmpty())
                .toList();
        if (valueTexts.isEmpty()) {
            return new Outcome.NoOp("/insert requires at least one value");
        }

        List<Object> facts = new ArrayList<>();
        for (String valueText : valueTexts) {
            FactConstructionResult result = factCodec.construct(valueText);
            if (result instanceof FactConstructionResult.Rejected rejected) {
                // Nothing constructed so far was ever inserted or handed to
                // FactHandleRegistry — returning here leaves both exactly as they were.
                return rejectedOutcome(rejected, valueText);
            }
            facts.add(((FactConstructionResult.Constructed) result).fact());
        }

        List<Outcome.Inserted> inserted = facts.stream().map(this::insertOne).toList();
        return inserted.size() == 1 ? inserted.getFirst() : new Outcome.InsertedMany(inserted);
    }

    private Outcome.Inserted insertOne(Object fact) {
        FactHandle handle = session().insert(fact);
        int handleId = factHandleRegistry.assign(handle);
        List<Outcome.FieldValue> fields = factCodec.fieldsOf(fact).stream()
                .map(field -> new Outcome.FieldValue(field.name(), field.renderedValue()))
                .toList();
        return new Outcome.Inserted(handleId, fact.getClass().getSimpleName(), fields);
    }

    private static Outcome rejectedOutcome(FactConstructionResult.Rejected rejected, String sourceText) {
        return new Outcome.Rejected(List.of(new Outcome.Diagnostic(
                Optional.empty(), rejected.message(), 1, OptionalInt.empty(), sourceText)));
    }

    /** The live session, resolved afresh at every use — D-22. */
    private KieSession session() {
        return sessionSupplier.get();
    }
}
