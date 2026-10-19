package dev.kierat.drlshell;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.function.Supplier;

import org.jspecify.annotations.Nullable;

import dev.kierat.drlshell.spi.AwaitResult;
import dev.kierat.drlshell.spi.BuildFailure;
import dev.kierat.drlshell.spi.Engine;
import dev.kierat.drlshell.spi.FactRef;
import dev.kierat.drlshell.spi.FactSnapshot;
import dev.kierat.drlshell.spi.FireReport;
import dev.kierat.drlshell.spi.GlobalDescriptor;
import dev.kierat.drlshell.spi.IncompatibleEngineException;
import dev.kierat.drlshell.spi.LimitedFacts;
import dev.kierat.drlshell.spi.OperationBoundary;
import dev.kierat.drlshell.spi.PendingActivation;
import dev.kierat.drlshell.spi.Primitive;
import dev.kierat.drlshell.spi.QueryDescriptor;
import dev.kierat.drlshell.spi.QueryResultSet;
import dev.kierat.drlshell.spi.RuleDescriptor;
import dev.kierat.drlshell.spi.TypeDescriptor;

/**
 * The guarded call site: every {@link Engine} a {@link Shell} holds is wrapped in one
 * of these, so that a connector compiled against an older shape of {@link Engine} - one whose
 * signature for a primitive this shell now calls differently - fails as {@link
 * IncompatibleEngineException} rather than as the raw {@link AbstractMethodError}/{@link
 * NoSuchMethodError} the JVM produces at the call site. A new primitive never trips this: it
 * arrives as a {@code default} method an old connector inherits unmodified, so reaching this
 * class's translation always means an existing primitive's signature changed underneath a
 * connector built for a different version.
 *
 * <p>{@link dev.kierat.drlshell.engine.LocalEngine} is never built against a stale
 * shape of this interface - it ships in the same jar - so wrapping it here is a no-op in
 * practice; the guard exists for whatever {@code Engine} a future connector supplies, and
 * wrapping unconditionally is what keeps the local and attached paths identical rather than
 * asking every caller to know which kind of session it is holding.
 */
final class GuardedEngine implements Engine {

    /**
     * Told the generation of every {@link FactSnapshot} this engine hands back - {@code Y10}
     * (post-M19 review). Only an <em>attached</em> session supplies one: its {@code $N} ids are
     * the engine's own, so the only record of which incarnation of the service an id belongs to
     * is the one that arrives with the snapshot. A local session supplies none, because {@code
     * FactHandleRegistry.assign} already recorded that at minting time and a later read must not
     * overwrite it ({@code d-stale}'s orphan detection depends on it not being overwritten).
     */
    interface GenerationObserver {
        void seen(int id, long generation);
    }

    private final Engine delegate;
    private final @Nullable GenerationObserver generationObserver;

    GuardedEngine(Engine delegate) {
        this(delegate, null);
    }

    GuardedEngine(Engine delegate, @Nullable GenerationObserver generationObserver) {
        this.delegate = delegate;
        this.generationObserver = generationObserver;
    }

    private Optional<FactSnapshot> observed(@Nullable FactSnapshot snapshot) {
        if (snapshot != null) {
            observe(snapshot);
        }
        return Optional.ofNullable(snapshot);
    }

    private List<FactSnapshot> observed(List<FactSnapshot> snapshots) {
        snapshots.forEach(this::observe);
        return snapshots;
    }

    private void observe(FactSnapshot snapshot) {
        if (generationObserver != null) {
            generationObserver.seen(snapshot.ref().id(), snapshot.ref().engineGeneration());
        }
    }

    private <T> T guarded(String primitive, Supplier<T> call) {
        try {
            return call.get();
        } catch (AbstractMethodError | NoSuchMethodError e) {
            throw new IncompatibleEngineException(
                    "this connector was built for a different version of the shell (" + primitive + ")", e);
        }
    }

    @Override
    public boolean supports(Primitive primitive) {
        return guarded("supports", () -> delegate.supports(primitive));
    }

    @Override
    public Optional<Description> describe() {
        return guarded("describe", delegate::describe);
    }

    @Override
    public OptionalLong engineGeneration() {
        return guarded("engineGeneration", delegate::engineGeneration);
    }

    @Override
    public List<TypeDescriptor> types() {
        return guarded("types", delegate::types);
    }

    @Override
    public List<FactSnapshot> facts(@Nullable String typeName) {
        return observed(guarded("facts", () -> delegate.facts(typeName)));
    }

    @Override
    public LimitedFacts facts(@Nullable String typeName, int limit) {
        LimitedFacts limited = guarded("facts", () -> delegate.facts(typeName, limit));
        return new LimitedFacts(observed(limited.facts()), limited.live());
    }

    @Override
    public Optional<FactSnapshot> fact(FactRef ref) {
        return observed(guarded("fact", () -> delegate.fact(ref)).orElse(null));
    }

    @Override
    public List<RuleDescriptor> rules() {
        return guarded("rules", delegate::rules);
    }

    @Override
    public List<QueryDescriptor> queries() {
        return guarded("queries", delegate::queries);
    }

    @Override
    public List<GlobalDescriptor> globals() {
        return guarded("globals", delegate::globals);
    }

    @Override
    public Optional<QueryResultSet> runQuery(String name, List<String> arguments) {
        return guarded("runQuery", () -> delegate.runQuery(name, arguments));
    }

    @Override
    public List<PendingActivation> pendingActivations() {
        return guarded("pendingActivations", delegate::pendingActivations);
    }

    @Override
    public Optional<String> sourceOf(int snippetId) {
        return guarded("sourceOf", () -> delegate.sourceOf(snippetId));
    }

    @Override
    public Optional<FactSnapshot> insert(String expression) {
        return observed(guarded("insert", () -> delegate.insert(expression)).orElse(null));
    }

    @Override
    public Optional<FactSnapshot> update(FactRef ref, String expression) {
        return observed(guarded("update", () -> delegate.update(ref, expression)).orElse(null));
    }

    @Override
    public boolean delete(FactRef ref) {
        return guarded("delete", () -> delegate.delete(ref));
    }

    @Override
    public Optional<FireReport> fire(int bound) {
        return guarded("fire", () -> delegate.fire(bound));
    }

    @Override
    public Optional<FireReport> fireAgendaGroup(String group) {
        return guarded("fireAgendaGroup", () -> delegate.fireAgendaGroup(group));
    }

    @Override
    public List<BuildFailure> install(int snippetId, String source) {
        return guarded("install", () -> delegate.install(snippetId, source));
    }

    @Override
    public List<BuildFailure> remove(int snippetId) {
        return guarded("remove", () -> delegate.remove(snippetId));
    }

    @Override
    public Optional<String> setGlobal(String name, String expression) {
        return guarded("setGlobal", () -> delegate.setGlobal(name, expression));
    }

    @Override
    public void cancel() {
        guarded("cancel", () -> {
            delegate.cancel();
            return null;
        });
    }

    @Override
    public AwaitResult await(OperationBoundary trigger, Duration deadline) {
        return guarded("await", () -> delegate.await(trigger, deadline));
    }

    @Override
    public void resume() {
        guarded("resume", () -> {
            delegate.resume();
            return null;
        });
    }

    @Override
    public void close() {
        guarded("close", () -> {
            delegate.close();
            return null;
        });
    }
}
