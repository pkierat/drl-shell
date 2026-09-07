package dev.kierat.drlshell.command;

import java.util.List;
import java.util.Set;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.Shell;
import dev.kierat.drlshell.memory.FactCodec;
import dev.kierat.drlshell.memory.FactConstructionResult;
import dev.kierat.drlshell.memory.ValueText;
import dev.kierat.drlshell.spi.Engine;
import dev.kierat.drlshell.spi.FactSnapshot;
import dev.kierat.drlshell.spi.Primitive;

/**
 * {@code /insert <value>[; <value>]}.
 *
 * <p>Splits the argument list on top-level semicolons, constructs every value first, and inserts
 * none of them until every one has succeeded. A rejection anywhere in the list leaves working
 * memory and the fact-handle registry exactly as they were, with no handle id consumed.
 *
 * <p>The pre-validation pass constructs each value through {@link FactCodec} directly rather than
 * through {@link Engine#insert} - {@code FactCodec} lives below the SPI but is not itself
 * kie-api, so reading it here costs nothing, and it is what makes "construct every value first,
 * insert none until every one succeeds" possible at all: {@link Engine#insert} constructs and
 * inserts in one call, with no way to validate without inserting. Each value is constructed a
 * second time, for real, when actually inserted - the same double-construction {@code
 * UpdateCommand}'s {@code --all} path already accepts for an identical reason.
 *
 * <p>Never fires: no rule runs as a result of an insert alone.
 */
final class InsertCommand implements ShellCommand {

    private final Engine engine;
    private final FactCodec factCodec;

    InsertCommand(Shell shell) {
        this.engine = shell.engine();
        this.factCodec = shell.factCodec();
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
    public Set<Primitive> requires() {
        return Set.of(Primitive.INSERT);
    }

    @Override
    public Outcome execute(String arguments) {
        List<String> valueTexts = ValueText.splitTopLevel(arguments, ';').stream()
                .map(String::strip)
                .filter(text -> !text.isEmpty())
                .toList();
        if (valueTexts.isEmpty()) {
            return new Outcome.NoOp("/insert requires at least one value");
        }

        for (String valueText : valueTexts) {
            FactConstructionResult result = factCodec.construct(valueText);
            if (result instanceof FactConstructionResult.Rejected(var message)) {
                // Nothing has been inserted yet - returning here leaves working memory and the
                // fact-handle registry exactly as they were.
                return Outcome.Rejected.of(message, valueText);
            }
        }

        List<Outcome.Inserted> inserted = valueTexts.stream().map(this::insertOne).toList();
        return inserted.size() == 1 ? inserted.getFirst() : new Outcome.InsertedMany(inserted);
    }

    private Outcome.Inserted insertOne(String valueText) {
        FactSnapshot snapshot = engine.insert(valueText).orElseThrow(() -> new IllegalStateException(
                "the local engine always supports insert - unreachable, since construction was "
                        + "already validated"));
        List<Outcome.FieldValue> fields = snapshot.fields().stream()
                .map(field -> new Outcome.FieldValue(field.name(), field.renderedValue()))
                .toList();
        return new Outcome.Inserted(snapshot.ref().id(), snapshot.typeName(), fields);
    }
}
