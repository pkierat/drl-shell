package dev.kierat.drlshell.command;

import java.util.ArrayList;
import java.util.LinkedHashSet;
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
import dev.kierat.drlshell.memory.FactHandleRegistry;

/**
 * {@code /delete $N [$M ...] | <pattern> | --all [<pattern>]}: the one command that removes an
 * entry from the fact-handle registry rather than only ever adding one.
 *
 * <p>A multi-id delete resolves every token first, read-only, and retracts nothing until every
 * one resolves: one unknown handle among several rejects the whole command and retracts none of
 * the others. A repeated id is de-duplicated in first-occurrence order rather than processed
 * twice.
 *
 * <p>A pattern is resolved to entries elsewhere, and the resulting entries run through the same
 * retraction path an explicit id uses. Zero matches is a warning; more than one match without
 * {@code --all} refuses the whole command and lists the matching ids.
 *
 * <p>Each fact's fields are read <em>before</em> the delete: a handle's object cannot be read
 * back once retracted. {@code --all}, alone or scoped to a pattern, reports only the count, and
 * never touches a definition.
 */
final class DeleteCommand implements ShellCommand {

    private final FactHandleRegistry factHandleRegistry;
    private final FactCodec factCodec;
    // A Supplier, never the KieSession itself. A session captured at construction goes on being
    // addressed after the live one is replaced - silently, because a discarded session that
    // has not been disposed still accepts every call.
    private final Supplier<KieSession> sessionSupplier;
    // A Supplier, never the RuleBase itself - a rule base captured at construction is the one
    // /reset would have thrown away.
    private final Supplier<RuleBase> ruleBaseSupplier;
    private final Supplier<PreambleBuilder.Preamble> preambleSupplier;

    DeleteCommand(Shell shell) {
        this.factHandleRegistry = shell.factHandleRegistry();
        this.factCodec = shell.factCodec();
        this.sessionSupplier = shell::session;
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
        List<FactHandleRegistry.Entry> entries = new ArrayList<>();
        List<String> unresolved = new ArrayList<>();
        for (String token : tokens) {
            Optional<FactHandle> handle = factHandleRegistry.resolve(token);
            if (handle.isEmpty() || !isLive(handle.get())) {
                unresolved.add(token);
            } else {
                entries.add(new FactHandleRegistry.Entry(Integer.parseInt(token.substring(1)), handle.get()));
            }
        }
        if (!unresolved.isEmpty()) {
            // Nothing below this point has run yet - no handle deleted, no id released - so
            // returning here leaves the session exactly as it was.
            return Outcome.Rejected.of("these handles are unknown or have been retracted: "
                    + String.join(", ", unresolved), trimmed);
        }

        List<Outcome.Retracted> retracted = entries.stream().map(this::retractOne).toList();
        return retracted.size() == 1 ? retracted.getFirst() : new Outcome.RetractedMany(retracted);
    }

    private Outcome deleteByPattern(String pattern, boolean all) {
        PatternAddress.Resolution resolution = PatternAddress.resolve(
                ruleBase(), preambleSupplier, factHandleRegistry, session(), pattern, all,
                "/delete's argument");
        return switch (resolution) {
            case PatternAddress.Resolution.NoMatches ignored -> FactAddressing.noMatches(pattern);
            case PatternAddress.Resolution.Ambiguous(var matchingIds) ->
                    FactAddressing.ambiguous(pattern, matchingIds);
            case PatternAddress.Resolution.Invalid(var message) -> FactAddressing.invalid(message, pattern);
            case PatternAddress.Resolution.Resolved(var entries) ->
                    all ? retractAllOf(entries) : retractOne(entries.getFirst());
        };
    }

    private Outcome.Retracted retractOne(FactHandleRegistry.Entry entry) {
        Object fact = session().getObject(entry.handle());
        List<Outcome.FieldValue> fields = factCodec.fieldsOf(fact).stream()
                .map(field -> new Outcome.FieldValue(field.name(), field.renderedValue()))
                .toList();
        String typeName = fact.getClass().getSimpleName();
        session().delete(entry.handle());
        factHandleRegistry.release("$" + entry.id());
        return new Outcome.Retracted(entry.id(), typeName, fields);
    }

    /**
     * A pattern-scoped {@code --all} never empties working memory: only what matched is gone,
     * and an unrelated pending activation elsewhere is untouched. So it reports that working
     * memory was <em>not</em> fully cleared, and the pending-work marker is left alone rather
     * than cleared on the strength of a retraction that never claimed to be complete.
     */
    private Outcome retractAllOf(List<FactHandleRegistry.Entry> entries) {
        for (FactHandleRegistry.Entry entry : entries) {
            session().delete(entry.handle());
            factHandleRegistry.release("$" + entry.id());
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
        factHandleRegistry.reconcile(session().getFactHandles());
        List<FactHandleRegistry.Entry> entries = factHandleRegistry.releaseAll();
        int retracted = 0;
        for (FactHandleRegistry.Entry entry : entries) {
            if (isLive(entry.handle())) {
                session().delete(entry.handle());
                retracted++;
            }
        }
        return new Outcome.AllRetracted(retracted);
    }

    /** Whether the handle still names a live fact - see {@link FactAddressing#isLive}. */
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
