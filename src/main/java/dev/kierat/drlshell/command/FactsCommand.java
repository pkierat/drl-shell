package dev.kierat.drlshell.command;

import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;

import org.jspecify.annotations.Nullable;
import org.kie.api.definition.type.FactType;
import org.kie.api.runtime.KieSession;
import org.kie.api.runtime.rule.FactHandle;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.PatternAddress;
import dev.kierat.drlshell.Shell;
import dev.kierat.drlshell.definitions.PreambleBuilder;
import dev.kierat.drlshell.engine.RuleBase;
import dev.kierat.drlshell.memory.FactCodec;
import dev.kierat.drlshell.memory.FactHandleRegistry;
import dev.kierat.drlshell.memory.FieldDetail;
import dev.kierat.drlshell.memory.FieldValue;

/**
 * {@code /facts [<TypeName> | $N | <pattern>]}: reads working memory back, in four shapes -
 * every live fact, every fact of one type, every fact matching a pattern, or one fact in full.
 *
 * <p>Never mutates. Every branch reads through the registry and the session's own object
 * lookup, and none inserts or retracts, so failure cannot corrupt session state structurally,
 * with no rollback path needed. It does reconcile the registry first: pure bookkeeping that
 * assigns an id to a handle a rule's consequence created and the shell never saw, so such a
 * fact is listed like any other rather than silently omitted.
 *
 * <p>An argument containing {@code (} is a constraint pattern, resolved through the same
 * single-addressable-pattern machinery {@code /delete} and {@code /update} use. Anything else
 * is a bare type name, filtering the listing if it resolves and named as unknown if it does
 * not.
 */
final class FactsCommand implements ShellCommand {

    private final FactHandleRegistry factHandleRegistry;
    private final FactCodec factCodec;
    // A Supplier, never the KieSession itself. A session captured at construction goes on being
    // addressed after the live one is replaced - silently, because a discarded session that has
    // not been disposed still accepts every call.
    private final Supplier<KieSession> sessionSupplier;
    private final Function<String, Optional<FactType>> typeResolver;
    // A Supplier, never the RuleBase itself - a rule base captured at construction is the one
    // /reset would have thrown away.
    private final Supplier<RuleBase> ruleBaseSupplier;
    private final Supplier<PreambleBuilder.Preamble> preambleSupplier;

    FactsCommand(Shell shell) {
        this.factHandleRegistry = shell.factHandleRegistry();
        this.factCodec = shell.factCodec();
        this.sessionSupplier = shell::session;
        this.typeResolver = name -> shell.ruleBase().factType(name);
        this.ruleBaseSupplier = shell::ruleBase;
        this.preambleSupplier = shell::rulePreamble;
    }

    @Override
    public String name() {
        return "facts";
    }

    @Override
    public String syntax() {
        return "/facts [<TypeName> | $N]";
    }

    @Override
    public String help() {
        return "List working memory, filtered to one type, or inspect one fact by id in full.";
    }

    @Override
    public String topic() {
        return "Working Memory";
    }

    @Override
    public String example() {
        return "/facts $1";
    }

    @Override
    public Outcome execute(String arguments) {
        factHandleRegistry.reconcile(session().getFactHandles());
        String trimmed = arguments.strip();
        if (trimmed.isEmpty()) {
            return listAll(null);
        }
        if (trimmed.startsWith("$")) {
            return inspect(trimmed);
        }
        if (trimmed.contains("(")) {
            return listByPattern(trimmed);
        }
        // A declared type is not the only kind of fact working memory can hold: /insert takes
        // any Java expression, and the listing above filters by a fact's runtime simple name
        // rather than by whether the type resolves. Refusing on the resolver alone said a type
        // was unknown while the listing had just printed a fact of exactly that name, so the
        // live session is checked too, against the same value the listing compares.
        if (typeResolver.apply(trimmed).isEmpty() && !anyLiveFactOfType(trimmed)) {
            return new Outcome.NoOp("unknown type '" + trimmed + "'");
        }
        return listAll(trimmed);
    }

    private boolean anyLiveFactOfType(String typeName) {
        return factHandleRegistry.entries().stream()
                .map(entry -> session().getObject(entry.handle()))
                .filter(java.util.Objects::nonNull)
                .anyMatch(fact -> fact.getClass().getSimpleName().equals(typeName));
    }

    /**
     * The same single-addressable-pattern resolution {@code /delete} and {@code /update} use,
     * with one difference: this always acts on every match. A read-only listing has no
     * "ambiguous, refuse and ask for --all" concept, so that resolution can never be produced
     * through this call.
     */
    private Outcome listByPattern(String pattern) {
        PatternAddress.Resolution resolution = PatternAddress.resolve(ruleBase(),
                preambleSupplier, factHandleRegistry, session(), pattern, true, "/facts's argument");
        return switch (resolution) {
            case PatternAddress.Resolution.NoMatches ignored -> new Outcome.FactsListed(List.of());
            case PatternAddress.Resolution.Invalid(var message) -> FactAddressing.invalid(message, pattern);
            case PatternAddress.Resolution.Resolved(var entries) ->
                    new Outcome.FactsListed(entries.stream().map(this::rowFor).toList());
            case PatternAddress.Resolution.Ambiguous ignored -> throw new IllegalStateException(
                    "PatternAddress.Ambiguous is unreachable: /facts always resolves with all=true");
        };
    }

    private Outcome.FactRow rowFor(FactHandleRegistry.Entry entry) {
        Object fact = session().getObject(entry.handle());
        return new Outcome.FactRow(entry.id(), fact.getClass().getSimpleName(), asOutcomeFields(fact));
    }

    /** The live rule base, resolved afresh at every use. */
    private RuleBase ruleBase() {
        return ruleBaseSupplier.get();
    }

    private Outcome listAll(@Nullable String typeFilter) {
        List<Outcome.FactRow> rows = factHandleRegistry.entries().stream()
                .map(this::toRow)
                .flatMap(Optional::stream)
                .filter(row -> typeFilter == null || typeFilter.equals(row.typeName()))
                .toList();
        return new Outcome.FactsListed(rows);
    }

    /**
     * Empty for a handle the session no longer resolves. A redefinition leaves the old handle
     * counted and still returned by the session, while looking the object up against that exact
     * handle answers null. The row is omitted rather than shown empty: with no object in hand
     * there is no type name to report either.
     *
     * <p>Every declared type's facts are retracted before a genuine redefinition is attempted,
     * so this is defensive depth against a stale handle arriving some other way, not a gap
     * reachable through the shell.
     */
    private Optional<Outcome.FactRow> toRow(FactHandleRegistry.Entry entry) {
        Object fact = session().getObject(entry.handle());
        if (fact == null) {
            return Optional.empty();
        }
        return Optional.of(new Outcome.FactRow(entry.id(), fact.getClass().getSimpleName(), asOutcomeFields(fact)));
    }

    private Outcome inspect(String token) {
        Optional<FactHandle> handle = factHandleRegistry.resolve(token);
        if (handle.isEmpty()) {
            return new Outcome.NoOp("no such fact " + token);
        }
        Object fact = session().getObject(handle.get());
        if (fact == null) {
            return new Outcome.NoOp("no such fact " + token);
        }
        // The token is exactly what this command accepts and the registry has just resolved,
        // so its numeric suffix is guaranteed present and valid.
        int handleId = Integer.parseInt(token.substring(1));
        List<Outcome.FactField> fields = factCodec.fieldDetailsOf(fact).stream()
                .map(FactsCommand::asOutcomeField)
                .toList();
        return new Outcome.FactInspected(handleId, fact.getClass().getSimpleName(), fields);
    }

    private List<Outcome.FieldValue> asOutcomeFields(Object fact) {
        return factCodec.fieldsOf(fact).stream().map(FactsCommand::asOutcomeField).toList();
    }

    private static Outcome.FieldValue asOutcomeField(FieldValue field) {
        return new Outcome.FieldValue(field.name(), field.renderedValue());
    }

    private static Outcome.FactField asOutcomeField(FieldDetail field) {
        return new Outcome.FactField(field.name(), field.declaredType(), field.renderedValue());
    }

    /** The live session, resolved afresh at every use. */
    private KieSession session() {
        return sessionSupplier.get();
    }
}
