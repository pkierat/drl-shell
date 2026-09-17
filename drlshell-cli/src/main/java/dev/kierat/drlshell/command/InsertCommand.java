package dev.kierat.drlshell.command;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.Shell;
import dev.kierat.drlshell.memory.FactCodec;
import dev.kierat.drlshell.memory.FactConstructionResult;
import dev.kierat.drlshell.memory.ValueText;
import dev.kierat.drlshell.spi.Engine;
import dev.kierat.drlshell.spi.EngineRefusedException;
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
    // Post-M19 review (Y1): the local pre-validation pass below reaches FactCodec, which is
    // bound to this shell's own RuleBase - so an attached session has to skip it entirely
    // rather than crash inside it.
    private final Supplier<Boolean> hasLocalContent;
    // US-57: /insert declares Primitive.INSERT, so the standing ask policy has something to say
    // about it - through the same one decision point /delete and /update already call.
    private final Confirmations confirmations;
    private final Waits waits;

    InsertCommand(Shell shell) {
        this.engine = shell.engine();
        this.factCodec = shell.factCodec();
        this.hasLocalContent = shell::hasLocalContent;
        this.confirmations = Confirmations.of(shell);
        this.waits = Waits.of(shell);
    }

    @Override
    public String name() {
        return "insert";
    }

    @Override
    public String syntax() {
        return "/insert [--force] [--wait <duration|forever>] <value>[; <value>]";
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
        Optional<Duration> deadline = ((Waits.Bound) resolution).deadline();
        return waits.applying(deadline, () -> doInsert(waited.remaining(), force));
    }

    private Outcome doInsert(String remaining, boolean force) {
        List<String> valueTexts = ValueText.splitTopLevel(remaining, ';').stream()
                .map(String::strip)
                .filter(text -> !text.isEmpty())
                .toList();
        if (valueTexts.isEmpty()) {
            return new Outcome.NoOp("/insert requires at least one value");
        }

        if (!hasLocalContent.get()) {
            return confirmations.maybeAsk(force, false, insertAction(valueTexts), List.of(),
                    () -> insertThroughEngine(valueTexts));
        }

        for (String valueText : valueTexts) {
            FactConstructionResult result = factCodec.construct(valueText);
            if (result instanceof FactConstructionResult.Rejected(var message)) {
                // Nothing has been inserted yet - returning here leaves working memory and the
                // fact-handle registry exactly as they were.
                return Outcome.Rejected.of(message, valueText);
            }
        }

        return confirmations.maybeAsk(force, false, insertAction(valueTexts), List.of(), () -> {
            List<Outcome.Inserted> inserted = valueTexts.stream().map(this::insertOne).toList();
            return inserted.size() == 1 ? inserted.getFirst() : new Outcome.InsertedMany(inserted);
        });
    }

    /**
     * {@code US-56}'s "the question names what changes, not just the verb", for a command whose
     * change is a value that does not exist yet: there are no {@code FactRow}s to preview, so the
     * author's own value text is the question. Local sessions never see it under the default
     * policy, exactly as before.
     */
    private static String insertAction(List<String> valueTexts) {
        return "insert " + String.join("; ", valueTexts);
    }

    /**
     * {@code Y1} (post-M19 review): an attached session has no {@code FactCodec} that can
     * construct anything - {@code Shell.factCodec()} is bound to a {@code RuleBase} this session
     * does not have - so the value text goes to {@link Engine#insert} unexamined, which is what
     * that primitive's own contract already required ("construction against session classes is
     * this engine's own business, never something a caller above this boundary performs itself").
     * Before this, every {@code /insert} against an attachment answered {@code
     * Outcome.InternalError}.
     *
     * <p><b>What is genuinely different here, and is reported rather than hidden:</b> the local
     * path validates every value before inserting any, so a bad second value inserts nothing.
     * This path cannot - only the engine can judge a value, and only by inserting it - so a
     * refusal after a success leaves the successes in place, and the refusal names them. Silently
     * keeping them would be the same class of half-done answer {@code P-6} exists to prevent.
     */
    private Outcome insertThroughEngine(List<String> valueTexts) {
        List<Outcome.Inserted> inserted = new ArrayList<>();
        for (String valueText : valueTexts) {
            try {
                inserted.add(insertOne(valueText));
            } catch (EngineRefusedException e) {
                if (inserted.isEmpty()) {
                    throw e;
                }
                throw new EngineRefusedException(e.getMessage() + " - this session validates a value "
                        + "only as the engine inserts it, so " + idsOf(inserted) + " "
                        + (inserted.size() == 1 ? "was" : "were") + " already inserted and remain");
            }
        }
        return inserted.size() == 1 ? inserted.getFirst() : new Outcome.InsertedMany(inserted);
    }

    private static String idsOf(List<Outcome.Inserted> inserted) {
        return inserted.stream().map(one -> "$" + one.handleId()).collect(Collectors.joining(", "));
    }

    private Outcome.Inserted insertOne(String valueText) {
        // Post-M19 review (Y7), for FireCommand.contradiction's own reason: Engine#insert answers
        // empty only for "unsupported", and the gate above dispatch has already been told the
        // opposite by supports(). A connector contradicting itself is a refusal, not this shell's
        // internal error - which is what the IllegalStateException here used to produce.
        FactSnapshot snapshot = engine.insert(valueText).orElseThrow(() -> new EngineRefusedException(
                "this engine declares it supports insert and then performed none - its supports() "
                        + "and insert() disagree, which is the connector's own defect"));
        List<Outcome.FieldValue> fields = snapshot.fields().stream()
                .map(field -> new Outcome.FieldValue(field.name(), field.renderedValue()))
                .toList();
        return new Outcome.Inserted(snapshot.ref().id(), snapshot.typeName(), fields);
    }
}
