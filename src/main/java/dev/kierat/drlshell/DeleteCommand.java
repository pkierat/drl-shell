package dev.kierat.drlshell;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.function.Supplier;

import org.kie.api.runtime.KieSession;
import org.kie.api.runtime.rule.FactHandle;

import dev.kierat.drlshell.definitions.PreambleBuilder;
import dev.kierat.drlshell.engine.RuleBase;
import dev.kierat.drlshell.memory.FactCodec;
import dev.kierat.drlshell.memory.FactHandleRegistry;

/**
 * {@code /delete $N [$M ...] | <pattern> | --all [<pattern>]} (US-18, US-19): the first
 * command to remove an entry from {@link FactHandleRegistry} rather than only ever add one.
 *
 * <p>A multi-id delete resolves every token first ({@link FactHandleRegistry#resolve}, purely
 * read-only) and retracts nothing until every one resolves — the same all-or-nothing
 * discipline {@code InsertCommand} already applies to a multi-value {@code /insert} (P-6): one
 * unknown handle among several rejects the whole command, retracting none of the others. A
 * repeated id is deduplicated in first-occurrence order rather than double-processed
 * (docs/user-stories.adoc US-18 amendment, task T1).
 *
 * <p>A pattern (US-19) reduces to one or more {@link FactHandleRegistry.Entry} through {@link
 * PatternAddress} first — this class never resolves a pattern itself — and the resulting
 * entries run through the identical retraction path {@code $N} already uses. Zero matches is a
 * warning-shaped {@code NoOp}, per the story's own wording; more than one match without
 * {@code --all} refuses the whole command and lists the matching ids, the same all-or-nothing
 * discipline the {@code $N} path already follows.
 *
 * <p>Each fact's fields are read through {@link FactCodec#fieldsOf} <em>before</em> the
 * session-level delete: a handle's object cannot be read back once retracted, the same
 * ordering lesson C-13 (solution-design.adoc) forces on US-14's later redeclare-retraction.
 * {@code /delete --all}, alone or scoped to a pattern, never reports individual values, only
 * the count, per the story's own wording — and never touches a definition, only
 * {@code KieSession.delete}.
 */
final class DeleteCommand implements ShellCommand {

    private final FactHandleRegistry factHandleRegistry;
    private final FactCodec factCodec;
    // D-22: a Supplier, never the KieSession itself. A session captured at construction goes on
    // being addressed after the live one is replaced — silently, because a discarded session
    // that has not been disposed still accepts every call (C-21).
    private final Supplier<KieSession> sessionSupplier;
    // D-22: a Supplier, never the RuleBase itself — a rule base captured at construction is the
    // one /reset would have thrown away.
    private final Supplier<RuleBase> ruleBaseSupplier;
    private final Runnable primeIfSafe;
    private final Supplier<PreambleBuilder.Preamble> preambleSupplier;

    DeleteCommand(FactHandleRegistry factHandleRegistry, FactCodec factCodec,
            Supplier<KieSession> session, Supplier<RuleBase> ruleBase, Runnable primeIfSafe,
            Supplier<PreambleBuilder.Preamble> preambleSupplier) {
        this.factHandleRegistry = factHandleRegistry;
        this.factCodec = factCodec;
        this.sessionSupplier = session;
        this.ruleBaseSupplier = ruleBase;
        this.primeIfSafe = primeIfSafe;
        this.preambleSupplier = preambleSupplier;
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
            // Nothing below this point has run yet — no handle has been deleted, no id
            // released — so returning here leaves the session exactly as it was (P-6).
            return rejected("these handles are unknown or have been retracted: "
                    + String.join(", ", unresolved), trimmed);
        }

        List<Outcome.Retracted> retracted = entries.stream().map(this::retractOne).toList();
        return retracted.size() == 1 ? retracted.get(0) : new Outcome.RetractedMany(retracted);
    }

    private Outcome deleteByPattern(String pattern, boolean all) {
        PatternAddress.Resolution resolution = PatternAddress.resolve(
                ruleBase(), primeIfSafe, preambleSupplier, factHandleRegistry, session(), pattern, all);
        return switch (resolution) {
            case PatternAddress.Resolution.NoMatches ignored ->
                    new Outcome.NoOp("'" + pattern + "' matches 0 facts");
            case PatternAddress.Resolution.Ambiguous ambiguous -> rejected(
                    "'" + pattern + "' matches " + ambiguous.matchingIds().size() + " facts ("
                            + PatternAddress.idsText(ambiguous.matchingIds()) + ") — use --all to act on all of them",
                    pattern);
            case PatternAddress.Resolution.Invalid invalid -> rejected(invalid.message(), pattern);
            case PatternAddress.Resolution.Resolved resolved ->
                    all ? retractAllOf(resolved.entries()) : retractOne(resolved.entries().get(0));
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

    private Outcome retractAllOf(List<FactHandleRegistry.Entry> entries) {
        for (FactHandleRegistry.Entry entry : entries) {
            session().delete(entry.handle());
            factHandleRegistry.release("$" + entry.id());
        }
        return new Outcome.AllRetracted(entries.size());
    }

    /**
     * US-18's "working memory is emptied and the number of retracted facts is reported" — where
     * <em>the session</em>, not this registry, is the authority on what working memory holds.
     * Trusting the registry alone got both halves of that sentence wrong, in opposite
     * directions:
     *
     * <ul>
     *   <li>A fact a rule's own consequence <em>inserted</em> never passes through {@link
     *       FactHandleRegistry#assign}, so it was neither deleted nor counted — working memory
     *       was not emptied, and said it was. Reconciling first closes that, the same discipline
     *       {@code FactsCommand} already applies before reading.
     *   <li>A fact a consequence <em>retracted</em> leaves its id mapped to a handle that names
     *       nothing, and was counted as though this command had retracted it. {@link #isLive}
     *       closes that.
     * </ul>
     *
     * <p>Every id is still released either way: an entry whose fact is already gone has nothing
     * left to name, so keeping it would only preserve the trap {@link #isLive} exists to catch.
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

    private static Outcome rejected(String message, String sourceText) {
        return new Outcome.Rejected(List.of(new Outcome.Diagnostic(
                Optional.empty(), message, 1, OptionalInt.empty(), sourceText)));
    }

    /**
     * Whether {@code handle} still names a live fact. A registry entry can outlive the fact it
     * points at: a rule's own consequence can call {@code delete($p)}, retracting the fact
     * without ever passing through this shell, and {@link FactHandleRegistry} — deliberately
     * session-unaware, and whose {@code reconcile} only ever <em>adds</em> — goes on mapping
     * {@code $n} to a handle {@code KieSession.getObject} now answers {@code null} for.
     *
     * <p>Both US-17's and US-18's own "reject an unknown handle" scenarios already cover this:
     * "unknown <em>or has been retracted</em>", "an id that is not live". Only the never-assigned
     * half was ever exercised. The retracted half reached {@code FactCodec} with a {@code null}
     * fact and threw a raw {@code NullPointerException} that propagated out of
     * {@code Shell.execute} and terminated the shell, taking the whole session with it — the
     * worst possible reading of P-6. Found driving the shaded jar while building D-22.
     */
    private boolean isLive(FactHandle handle) {
        return session().getObject(handle) != null;
    }

    /** The live session, resolved afresh at every use — D-22. */
    private KieSession session() {
        return sessionSupplier.get();
    }

    /** The live rule base, resolved afresh at every use — D-22. */
    private RuleBase ruleBase() {
        return ruleBaseSupplier.get();
    }
}
