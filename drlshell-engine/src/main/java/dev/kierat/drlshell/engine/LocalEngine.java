package dev.kierat.drlshell.engine;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.function.Supplier;

import org.jspecify.annotations.Nullable;
import org.kie.api.runtime.rule.AgendaGroup;
import org.kie.api.runtime.rule.FactHandle;
import org.kie.api.runtime.rule.QueryResults;
import org.kie.api.runtime.rule.QueryResultsRow;

import dev.kierat.drlshell.memory.AgendaInspector;
import dev.kierat.drlshell.memory.FactCodec;
import dev.kierat.drlshell.memory.FactConstructionResult;
import dev.kierat.drlshell.memory.FactHandleRegistry;
import dev.kierat.drlshell.memory.FieldDetail;
import dev.kierat.drlshell.spi.BuildFailure;
import dev.kierat.drlshell.spi.Engine;
import dev.kierat.drlshell.spi.EngineRefusedException;
import dev.kierat.drlshell.spi.EngineStaleReferenceException;
import dev.kierat.drlshell.spi.FactRef;
import dev.kierat.drlshell.spi.FactSnapshot;
import dev.kierat.drlshell.spi.FieldDescriptor;
import dev.kierat.drlshell.spi.FireReport;
import dev.kierat.drlshell.spi.GlobalDescriptor;
import dev.kierat.drlshell.spi.PendingActivation;
import dev.kierat.drlshell.spi.Primitive;
import dev.kierat.drlshell.spi.QueryDescriptor;
import dev.kierat.drlshell.spi.QueryResultSet;
import dev.kierat.drlshell.spi.QueryRow;
import dev.kierat.drlshell.spi.RuleDescriptor;
import dev.kierat.drlshell.spi.TypeDescriptor;

/**
 * {@link Engine}, wrapping today's {@link RuleBase} and the {@code KieSession} it holds.
 *
 * <p>Takes {@link FactCodec}, {@link FactHandleRegistry} and {@link RuleBaseInspector} from its
 * caller rather than building its own: {@code Shell} holds exactly one of each, and several
 * commands read them directly, so a second, independent set inside this class would fork the
 * {@code $N} id space the moment a fact was inserted through it. {@code RuleBase} is the one
 * collaborator that is genuinely replaced in place over a session's lifetime, so it alone is
 * taken as a {@code Supplier} rather than captured directly.
 *
 * <p>Two deliberate simplifications, both because the primitives they affect have no caller yet:
 *
 * <ul>
 * <li>{@link #install}/{@link #remove} give every resource an empty preamble rather than
 * {@code Shell}'s own, which threads bookkeeping of what is currently active - bookkeeping this
 * class deliberately has no access to. A resource that needs an import or a global therefore does
 * not compile through this path today, and diagnostics are not yet offset with full precision.
 * <li>{@link #runQuery} runs a named query directly against the session, genuinely read-only, but
 * does not support the output-hole syntax that needs the query's own verbatim source to resolve
 * every LHS-bound identifier.
 * </ul>
 */
public final class LocalEngine implements Engine {

    private final Supplier<RuleBase> ruleBaseSupplier;
    private final FactCodec factCodec;
    private final FactHandleRegistry factHandleRegistry;
    private final RuleBaseInspector ruleBaseInspector;
    private final Map<Integer, InstalledResource> installed = new LinkedHashMap<>();

    public LocalEngine(Supplier<RuleBase> ruleBaseSupplier, FactCodec factCodec,
            FactHandleRegistry factHandleRegistry, RuleBaseInspector ruleBaseInspector) {
        this.ruleBaseSupplier = ruleBaseSupplier;
        this.factCodec = factCodec;
        this.factHandleRegistry = factHandleRegistry;
        this.ruleBaseInspector = ruleBaseInspector;
    }

    private RuleBase ruleBase() {
        return ruleBaseSupplier.get();
    }

    /**
     * Everything except {@link Primitive#AWAIT}: watching the local engine is meaningless when
     * the author is the one driving it, so this is the one primitive a local session declines
     * honestly rather than answering {@code true} the way it answers for everything else.
     */
    @Override
    public boolean supports(Primitive primitive) {
        return primitive != Primitive.AWAIT;
    }

    @Override
    public Optional<Description> describe() {
        return Optional.of(new Description("Drools (in-process)", factHandleRegistry.currentGeneration()));
    }

    @Override
    public OptionalLong engineGeneration() {
        return OptionalLong.of(factHandleRegistry.currentGeneration());
    }

    @Override
    public List<TypeDescriptor> types() {
        return ruleBaseInspector.types().stream()
                .map(type -> new TypeDescriptor(type.name(), type.fields().stream()
                        .map(field -> new FieldDescriptor(field.name(), field.type()))
                        .toList()))
                .toList();
    }

    @Override
    public List<FactSnapshot> facts(@Nullable String typeName) {
        factHandleRegistry.reconcile(ruleBase().session().getFactHandles());
        return factHandleRegistry.entries().stream()
                .flatMap(entry -> snapshotOf(entry.id(), entry.handle()).stream())
                .filter(snapshot -> typeName == null || typeName.equals(snapshot.typeName()))
                .toList();
    }

    @Override
    public Optional<FactSnapshot> fact(FactRef ref) {
        requireCurrentGeneration(ref);
        return factHandleRegistry.resolve("$" + ref.id())
                .flatMap(handle -> snapshotOf(ref.id(), handle));
    }

    private void requireCurrentGeneration(FactRef ref) {
        if (ref.engineGeneration() != factHandleRegistry.currentGeneration()) {
            throw new EngineStaleReferenceException("$" + ref.id() + " is from a generation "
                    + "this engine no longer holds");
        }
    }

    private Optional<FactSnapshot> snapshotOf(int id, FactHandle handle) {
        Object fact = ruleBase().session().getObject(handle);
        if (fact == null) {
            return Optional.empty();
        }
        return Optional.of(new FactSnapshot(new FactRef(id, factHandleRegistry.currentGeneration()),
                fact.getClass().getSimpleName(), fieldsOf(fact)));
    }

    private List<FactSnapshot.Field> fieldsOf(Object fact) {
        return factCodec.fieldDetailsOf(fact).stream()
                .map(LocalEngine::toSnapshotField)
                .toList();
    }

    private static FactSnapshot.Field toSnapshotField(FieldDetail field) {
        return new FactSnapshot.Field(field.name(), field.declaredType(), field.renderedValue());
    }

    @Override
    public List<RuleDescriptor> rules() {
        return ruleBaseInspector.rules().stream()
                .map(rule -> new RuleDescriptor(rule.name(), rule.salience(), rule.agendaGroup(),
                        rule.noLoop(), rule.lockOnActive(), rule.dialect()))
                .toList();
    }

    @Override
    public List<QueryDescriptor> queries() {
        return ruleBase().kiePackage()
                .map(kiePackage -> kiePackage.getQueries().stream()
                        .map(query -> new QueryDescriptor(query.getName()))
                        .toList())
                .orElseGet(List::of);
    }

    @Override
    public List<GlobalDescriptor> globals() {
        return ruleBase().kiePackage()
                .map(kiePackage -> kiePackage.getGlobalVariables().stream()
                        .map(global -> new GlobalDescriptor(global.getName(), global.getType(),
                                factCodec.renderAny(ruleBase().session().getGlobals().get(global.getName()))))
                        .toList())
                .orElseGet(List::of);
    }

    @Override
    public Optional<QueryResultSet> runQuery(String name, List<String> arguments) {
        if (!ruleBase().hasQuery(name)) {
            return Optional.empty();
        }
        Object[] evaluated = new Object[arguments.size()];
        for (int i = 0; i < arguments.size(); i++) {
            String argument = arguments.get(i);
            try {
                evaluated[i] = factCodec.evaluateExpression(argument);
            } catch (RuntimeException e) {
                throw new EngineRefusedException(
                        "argument " + (i + 1) + " ('" + argument + "') " + e.getMessage());
            }
        }

        QueryResults results;
        try {
            results = ruleBase().session().getQueryResults(name, evaluated);
        } catch (RuntimeException e) {
            throw new EngineRefusedException(e.getMessage());
        }

        List<String> columns = List.of(results.getIdentifiers());
        List<QueryRow> rows = new ArrayList<>();
        for (QueryResultsRow row : results) {
            rows.add(new QueryRow(columns.stream().map(column -> factCodec.renderAny(row.get(column))).toList()));
        }
        return Optional.of(new QueryResultSet(columns, rows));
    }

    @Override
    public List<PendingActivation> pendingActivations() {
        ruleBase().session().fireAllRules(0);
        return ruleBase().pendingActivations().stream()
                .map(match -> new PendingActivation(match.getRule().getName(), match.getSalience(),
                        match.getObjects().stream().map(factCodec::renderAny).toList()))
                .toList();
    }

    @Override
    public Optional<String> sourceOf(int snippetId) {
        return Optional.ofNullable(installed.get(snippetId)).map(InstalledResource::source);
    }

    @Override
    public Optional<FactSnapshot> insert(String expression) {
        Object fact = construct(expression);
        FactHandle handle = ruleBase().session().insert(fact);
        int id = factHandleRegistry.assign(handle);
        return Optional.of(new FactSnapshot(new FactRef(id, factHandleRegistry.currentGeneration()),
                fact.getClass().getSimpleName(), fieldsOf(fact)));
    }

    @Override
    public Optional<FactSnapshot> update(FactRef ref, String expression) {
        requireCurrentGeneration(ref);
        FactHandle handle = liveHandleOrRefuse(ref);
        Object current = ruleBase().session().getObject(handle);
        Object updated = construct(expression);
        if (!current.getClass().equals(updated.getClass())) {
            throw new EngineRefusedException("an update may not change a fact's type (found "
                    + current.getClass().getSimpleName() + ", got " + updated.getClass().getSimpleName()
                    + ") - use /delete then /insert instead");
        }
        if (factCodec.fieldsEqual(current, updated)) {
            return Optional.empty();
        }
        ruleBase().session().update(handle, updated);
        return Optional.of(new FactSnapshot(ref, updated.getClass().getSimpleName(), fieldsOf(updated)));
    }

    @Override
    public boolean delete(FactRef ref) {
        requireCurrentGeneration(ref);
        Optional<FactHandle> handle = factHandleRegistry.resolve("$" + ref.id());
        if (handle.isEmpty() || ruleBase().session().getObject(handle.get()) == null) {
            return false;
        }
        ruleBase().session().delete(handle.get());
        factHandleRegistry.release("$" + ref.id());
        return true;
    }

    private Object construct(String expression) {
        FactConstructionResult result = factCodec.construct(expression);
        if (result instanceof FactConstructionResult.Rejected(var message)) {
            throw new EngineRefusedException(message);
        }
        return ((FactConstructionResult.Constructed) result).fact();
    }

    private FactHandle liveHandleOrRefuse(FactRef ref) {
        Optional<FactHandle> handle = factHandleRegistry.resolve("$" + ref.id());
        if (handle.isEmpty() || ruleBase().session().getObject(handle.get()) == null) {
            throw new EngineRefusedException(
                    "the handle $" + ref.id() + " is unknown or has been retracted");
        }
        return handle.get();
    }

    @Override
    public Optional<FireReport> fire(int bound) {
        AgendaInspector.Bound max =
                bound < 0 ? AgendaInspector.Bound.UNBOUNDED : AgendaInspector.Bound.of(bound);
        AgendaInspector.FireResult result = AgendaInspector.fire(ruleBase().session(), max);
        return Optional.of(switch (result) {
            case AgendaInspector.FireResult.Completed(var total, var byRule, var limitReached, var output) ->
                    new FireReport.Completed(total, toRuleFirings(byRule), limitReached, output);
            case AgendaInspector.FireResult.Threw(var fired, var byRule, var ruleName, var message, var cause,
                    var output) -> new FireReport.Failed(fired, toRuleFirings(byRule), ruleName, message, cause,
                    output);
        });
    }

    private static List<FireReport.RuleFiring> toRuleFirings(List<AgendaInspector.RuleFiring> firings) {
        return firings.stream().map(f -> new FireReport.RuleFiring(f.ruleName(), f.count())).toList();
    }

    @Override
    public Optional<FireReport> fireAgendaGroup(String group) {
        boolean groupDeclared = ruleBaseInspector.rules().stream()
                .anyMatch(rule -> group.equals(rule.agendaGroup()));
        // Checked directly against the session's agenda rather than trusted to follow from the
        // declaration alone - the two have been observed to disagree.
        AgendaGroup agendaGroup = groupDeclared ? ruleBase().session().getAgenda().getAgendaGroup(group) : null;
        if (!groupDeclared || agendaGroup == null) {
            return Optional.empty();
        }
        agendaGroup.setFocus();
        return Optional.of(fireGroupOnly(group));
    }

    private FireReport fireGroupOnly(String group) {
        int totalFired = 0;
        List<FireReport.RuleFiring> byRule = new ArrayList<>();
        StringBuilder consequenceOutput = new StringBuilder();

        while (anyPendingActivationInGroup(group)) {
            AgendaInspector.FireResult step =
                    AgendaInspector.fire(ruleBase().session(), AgendaInspector.Bound.of(1));
            switch (step) {
                case AgendaInspector.FireResult.Completed(var total, var stepByRule, var ignored, var output) -> {
                    if (total == 0) {
                        return new FireReport.Completed(totalFired, byRule, false, finish(consequenceOutput));
                    }
                    totalFired += total;
                    mergeInto(byRule, toRuleFirings(stepByRule));
                    appendOutput(consequenceOutput, output);
                }
                case AgendaInspector.FireResult.Threw(var firedBeforeFailure, var stepByRule, var ruleName,
                        var message, var cause, var output) -> {
                    totalFired += firedBeforeFailure;
                    mergeInto(byRule, toRuleFirings(stepByRule));
                    appendOutput(consequenceOutput, output);
                    return new FireReport.Failed(
                            totalFired, byRule, ruleName, message, cause, finish(consequenceOutput));
                }
            }
        }
        return new FireReport.Completed(totalFired, byRule, false, finish(consequenceOutput));
    }

    private boolean anyPendingActivationInGroup(String group) {
        ruleBase().session().fireAllRules(0);
        return ruleBase().pendingActivations().stream()
                .anyMatch(match -> group.equals(groupOf(match.getRule().getName())));
    }

    private @Nullable String groupOf(String ruleName) {
        return ruleBaseInspector.rule(ruleName).map(RuleBaseInspector.RuleAttributes::agendaGroup).orElse(null);
    }

    private static void mergeInto(List<FireReport.RuleFiring> accumulated, List<FireReport.RuleFiring> step) {
        for (FireReport.RuleFiring firing : step) {
            int index = indexOfRule(accumulated, firing.ruleName());
            if (index >= 0) {
                FireReport.RuleFiring existing = accumulated.get(index);
                accumulated.set(index, new FireReport.RuleFiring(existing.ruleName(), existing.count() + firing.count()));
            } else {
                accumulated.add(firing);
            }
        }
    }

    private static int indexOfRule(List<FireReport.RuleFiring> firings, String ruleName) {
        for (int i = 0; i < firings.size(); i++) {
            if (firings.get(i).ruleName().equals(ruleName)) {
                return i;
            }
        }
        return -1;
    }

    private static void appendOutput(StringBuilder accumulated, String piece) {
        if (piece.isBlank()) {
            return;
        }
        if (!accumulated.isEmpty()) {
            accumulated.append('\n');
        }
        accumulated.append(piece);
    }

    private static String finish(StringBuilder consequenceOutput) {
        return consequenceOutput.toString().stripTrailing();
    }

    @Override
    public List<BuildFailure> install(int snippetId, String source) {
        String path = ruleBase().pathFor(new SnippetId(snippetId));
        RuleBase.Preamble preamble = ruleBase().buildPreamble(List.of(), List.of());
        String content = preamble.text() + source;

        InstalledResource previous = installed.get(snippetId);
        RuleBase.BuildResult result = previous != null
                ? ruleBase().replace(previous.path(), path, content)
                : ruleBase().add(path, content);

        return switch (result) {
            case RuleBase.BuildResult.Success(var remapped) -> {
                installed.put(snippetId, new InstalledResource(path, source));
                if (!remapped.isEmpty()) {
                    factHandleRegistry.bumpGeneration();
                    factHandleRegistry.remapAfterEngineReplacement(remapped);
                }
                yield List.of();
            }
            case RuleBase.BuildResult.Rejected(var failures) -> {
                factHandleRegistry.remapAfterEngineReplacement(ruleBase().lastRejectionRecoveryRemap());
                yield failures.stream().map(f -> toBuildFailure(f, preamble.lineCount())).toList();
            }
        };
    }

    @Override
    public List<BuildFailure> remove(int snippetId) {
        InstalledResource existing = installed.get(snippetId);
        if (existing == null) {
            return List.of();
        }
        RuleBase.BuildResult result = ruleBase().remove(existing.path());
        return switch (result) {
            case RuleBase.BuildResult.Success(var remapped) -> {
                installed.remove(snippetId);
                if (!remapped.isEmpty()) {
                    factHandleRegistry.bumpGeneration();
                }
                factHandleRegistry.remapAfterEngineReplacement(remapped);
                yield List.of();
            }
            case RuleBase.BuildResult.Rejected(var failures) ->
                    failures.stream().map(f -> toBuildFailure(f, 0)).toList();
        };
    }

    private static BuildFailure toBuildFailure(RuleBase.BuildFailure failure, int preambleLineCount) {
        return new BuildFailure(failure.snippetId(), failure.message(), failure.line() - preambleLineCount,
                failure.column());
    }

    @Override
    public Optional<String> setGlobal(String name, String expression) {
        Object value;
        try {
            value = factCodec.evaluateExpression(expression);
        } catch (RuntimeException e) {
            throw new EngineRefusedException(e.getMessage());
        }
        try {
            ruleBase().session().setGlobal(name, value);
        } catch (RuntimeException e) {
            throw new EngineRefusedException(e.getMessage());
        }
        return Optional.of(factCodec.renderAny(value));
    }

    private record InstalledResource(String path, String source) {}
}
