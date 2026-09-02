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
 * {@code /facts [<TypeName> | $N]}: reads working memory back, in three shapes - every live
 * fact, every fact of one type, or one fact in full. Never mutates working memory or the rule
 * base: every branch reads through {@link FactHandleRegistry#entries()} and
 * {@link KieSession#getObject}, none calls {@code session.insert} or any retraction, so
 * failure never corrupts session state, structurally, with no rollback path needed. It does
 * call {@link FactHandleRegistry#reconcile} first - pure bookkeeping that assigns a {@code $N}
 * to a handle a rule's own consequence created (via {@code insert} or {@code insertLogical})
 * and the shell never saw, so such a fact is listed like any other rather than silently
 * omitted; it never touches the session or a fact's identity.
 *
 * <p>Argument dispatch: {@code $N} inspects one fact in full; an argument containing {@code (}
 * is a constraint pattern, resolved through {@link PatternAddress} - the identical
 * single-addressable-pattern machinery {@code /delete}/{@code /update} already use, making
 * this command's own third caller of it; anything else is taken as a bare type name, filtering
 * the listing if it resolves and naming it as unknown if it does not.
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
    // /reset would have thrown away. The same three PatternAddress-facing dependencies
    // DeleteCommand/UpdateCommand already carry.
    private final Supplier<RuleBase> ruleBaseSupplier;
    private final Runnable primeIfSafe;
    private final Supplier<PreambleBuilder.Preamble> preambleSupplier;

    FactsCommand(Shell shell) {
        this.factHandleRegistry = shell.factHandleRegistry();
        this.factCodec = shell.factCodec();
        this.sessionSupplier = shell::session;
        this.typeResolver = name -> shell.ruleBase().factType(name);
        this.ruleBaseSupplier = shell::ruleBase;
        this.primeIfSafe = shell::primeAgendaIfSafe;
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
        // post-M8 review S9: a declared type is not the only kind of fact working memory can
        // hold - /insert <java expression> (US-16) constructs anything, and this command's own
        // listAll already filters by a fact's runtime simple name (row.typeName()), not by
        // whether a FactType resolves it. Refusing here on typeResolver alone said a type was
        // "unknown" while the very listing above it had just printed a fact of exactly that
        // name - checked against the live session, the same value listAll's own filter compares
        // against, before refusing.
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
     * {@code /facts} filtering by a pattern is exactly what {@code /delete}/{@code /update}
     * already resolve through {@link PatternAddress} - a single addressable pattern - with one
     * difference. {@code all} is unconditionally {@code true}: a read-only listing has no
     * "ambiguous, refuse and ask for {@code --all}" concept the way a mutating command does -
     * every match is exactly what this command should show, so {@code Resolution.Ambiguous}
     * can never actually be produced through this call.
     */
    private Outcome listByPattern(String pattern) {
        PatternAddress.Resolution resolution = PatternAddress.resolve(ruleBase(), primeIfSafe,
                preambleSupplier, factHandleRegistry, session(), pattern, true, "/facts's argument");
        return switch (resolution) {
            case PatternAddress.Resolution.NoMatches ignored -> new Outcome.FactsListed(List.of());
            case PatternAddress.Resolution.Invalid(var message) -> new Outcome.Rejected(
                    List.of(new Outcome.Diagnostic(null, message, 1, null, pattern)));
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
     * {@link Optional#empty()} for a handle {@code KieSession.getObject} no longer resolves.
     * A {@code declare} redefinition leaves the old handle counted by {@code getFactCount()}
     * and still returned by {@code getFactHandles()}, yet {@code getObject} against that exact
     * handle returns {@code null} - even though the same fact instance is still reachable
     * through {@code getObjects()}. The row is silently omitted rather than shown empty: with
     * no object in hand, this command has no type name to report either. Every declared type's
     * facts are retracted before a genuine redefinition is attempted, so this branch is
     * defensive depth against a stale handle reaching {@code /facts} some other way, not a
     * reachable-through-the-shell gap.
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
        // token is exactly what /facts $N accepts and FactHandleRegistry just resolved
        // successfully, so its numeric suffix is guaranteed present and valid - the same
        // shape FactHandleRegistry.resolve itself already validated.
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
