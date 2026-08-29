package dev.kierat.drlshell.engine;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

import org.drools.base.definitions.rule.impl.RuleImpl;
import org.kie.api.definition.KieDefinition.KnowledgeType;
import org.kie.api.definition.KiePackage;
import org.kie.api.definition.rule.Rule;
import org.kie.api.definition.type.FactType;

/**
 * The engine-layer reader `/rules`/`/types` are built on (US-28): {@code KiePackage}/{@code
 * Rule}/{@code FactType} in, plain records out. Knows nothing of {@code SnippetStore} — the
 * snippet id and verbatim source a listing also needs are a join the command layer performs
 * (D-19), not this class's concern.
 *
 * <p>The one place this project casts to {@code RuleImpl} (C-15): {@code kie-api}'s own
 * {@code Rule} exposes neither salience nor agenda group, both of which exist only on the
 * runtime object every {@code Rule} actually is, in {@code drools-base}, not {@code kie-api}.
 * Measured identical under both engine profiles this project ships before this cast was
 * written (C-15's own spike) — but still an internal class, so every read here is guarded by
 * {@code instanceof} and degrades to reporting nothing rather than throwing if that shape
 * ever changes upstream.
 *
 * <p>Takes a {@code Supplier}, not a cached {@code KiePackage}: a genuine {@code declare}
 * redefinition regenerates the whole package (C-14), so a reference captured once would
 * silently describe a package that no longer backs the live session.
 */
public final class RuleBaseInspector {

    private final Supplier<Optional<KiePackage>> kiePackage;

    public RuleBaseInspector(Supplier<Optional<KiePackage>> kiePackage) {
        this.kiePackage = kiePackage;
    }

    /** Every compiled rule, never a query (C-15: {@code getKnowledgeType()}, not {@code instanceof Query}). */
    public List<RuleAttributes> rules() {
        return kiePackage.get()
                .map(kp -> kp.getRules().stream()
                        .filter(rule -> rule.getKnowledgeType() == KnowledgeType.RULE)
                        .map(RuleBaseInspector::toAttributes)
                        .toList())
                .orElseGet(List::of);
    }

    /** One rule's attributes by name, if a rule (never a query) by that name exists. */
    public Optional<RuleAttributes> rule(String name) {
        return rules().stream().filter(r -> r.name().equals(name)).findFirst();
    }

    /**
     * Every declared type, with its fields in declaration order, sorted by name —
     * {@code KiePackage.getFactTypes()} itself does not preserve declaration order (measured:
     * unlike {@code getRules()}, its iteration order is not stable across identical builds),
     * so this class imposes the one deterministic order a listing actually needs rather than
     * exposing that instability to a caller.
     */
    public List<TypeAttributes> types() {
        return kiePackage.get()
                .map(kp -> kp.getFactTypes().stream()
                        .map(RuleBaseInspector::toTypeAttributes)
                        .sorted(Comparator.comparing(TypeAttributes::name))
                        .toList())
                .orElseGet(List::of);
    }

    /** Declared types/queries/functions/globals, for `/rules`'s own "summarised by count" line. */
    public Counts counts() {
        return kiePackage.get()
                .map(kp -> new Counts(kp.getFactTypes().size(), kp.getQueries().size(),
                        kp.getFunctionNames().size(), kp.getGlobalVariables().size()))
                .orElse(new Counts(0, 0, 0, 0));
    }

    private static RuleAttributes toAttributes(Rule rule) {
        if (rule instanceof RuleImpl impl) {
            Optional<String> agendaGroup = impl.isMainAgendaGroup() ? Optional.empty() : Optional.of(impl.getAgendaGroup());
            return new RuleAttributes(rule.getName(), impl.getSalienceValue(), agendaGroup,
                    impl.isNoLoop(), impl.isLockOnActive(), impl.getDialect());
        }
        // Defensive depth, not a reachable path under either engine profile this project
        // ships (C-15's own spike) — never throws for a shape this class does not recognise.
        return new RuleAttributes(rule.getName(), 0, Optional.empty(), false, false, "unknown");
    }

    private static TypeAttributes toTypeAttributes(FactType factType) {
        List<FieldAttribute> fields = factType.getFields().stream()
                .map(field -> new FieldAttribute(field.getName(), field.getType().getSimpleName()))
                .toList();
        return new TypeAttributes(factType.getSimpleName(), fields);
    }

    /**
     * One rule's readable attributes (US-28). {@code agendaGroup} is {@link Optional#empty()}
     * whenever the rule declared none — never the engine's own default literal, so a rule is
     * never shown as though its author assigned a group they did not.
     */
    public record RuleAttributes(String name, int salience, Optional<String> agendaGroup,
            boolean noLoop, boolean lockOnActive, String dialect) {}

    /** One declared type's simple name and fields, in declaration order. */
    public record TypeAttributes(String name, List<FieldAttribute> fields) {}

    /** One field of a {@link TypeAttributes}: name paired with its declared type's simple name. */
    public record FieldAttribute(String name, String type) {}

    /**
     * Declared types/queries/functions/globals (US-28's "summarised by count"). {@code
     * import} is deliberately absent — a {@code SnippetStore} concept this class does not
     * touch (D-19).
     */
    public record Counts(int types, int queries, int functions, int globals) {}
}
