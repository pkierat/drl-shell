package dev.kierat.drlshell.spi;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;

import org.jspecify.annotations.Nullable;

/**
 * The abstraction over a rule engine's session that the shell commands need - the boundary
 * {@code Q-4} decided in shell-owned primitives rather than {@code kie-api} types, so that a
 * connector for an engine in another process never has to fabricate a {@code FactHandle}, a
 * {@code FactType} or a {@code KiePackage} for a session it does not hold.
 *
 * <p><b>Every method here has a working default, and every default declines cheaply rather than
 * throwing</b> ({@code d-unsupported} of the M16 plan). A read declines by answering an empty or
 * absent result; a write declines the same way - {@link #delete} answers {@code false}, every
 * other write answers an empty {@link Optional} or an empty {@link List}. A class that implements
 * nothing but this interface therefore compiles, answers "unsupported" for everything, and throws
 * nothing - which is what makes it possible to write a connector by overriding only the
 * primitives it actually offers.
 *
 * <p><b>Capability is data, not a side effect of calling an operation.</b> {@link
 * #supports(Primitive)} is what {@code /help} reads to mark a command available or not; nothing
 * above this boundary invokes a primitive merely to discover whether it exists. A caller that
 * skips the check anyway sees the same "declined" default any unsupported call answers with -
 * {@code supports} is a convenience for saying so cheaply, not the only way it is expressed.
 *
 * <p><b>The failure vocabulary once a primitive is genuinely invoked</b> - "refused" and
 * "disconnected", the other two thirds of {@code Q-5}'s three-way vocabulary - is thrown, not
 * returned: {@link EngineRefusedException} when the engine understood the request and declined
 * it, {@link EngineUnavailableException} when it cannot be reached at all, and {@link
 * IncompatibleEngineException} at the guarded call site a caller wraps every invocation in, for
 * the version mismatch {@code Q-7} turns a raw {@link AbstractMethodError}/{@link
 * NoSuchMethodError} into. None of the three is ever thrown by a default method on this interface.
 *
 * <p>Every value crossing this interface is one of the records in this package, already rendered
 * to text where the underlying value is a live object - never a {@code kie-api} type, and never
 * {@code Outcome} ({@code Q-5}: {@code Outcome} belongs to the shell, and a connector neither
 * constructs one nor switches over one).
 */
public interface Engine {

    /** Whether this engine offers {@code primitive} - the data {@code /help} is built on. */
    default boolean supports(Primitive primitive) {
        return false;
    }

    /** Names the engine and the engine generation {@link FactRef}s are currently minted under. */
    default Optional<Description> describe() {
        return Optional.empty();
    }

    /**
     * The engine generation alone, for validating a {@link FactRef} minted earlier without
     * re-describing the whole engine. {@link OptionalLong#empty()} exactly when {@link
     * #describe()} would answer {@link Optional#empty()}.
     */
    default OptionalLong engineGeneration() {
        return OptionalLong.empty();
    }

    /** Every declared type, with its fields in declaration order. */
    default List<TypeDescriptor> types() {
        return List.of();
    }

    /**
     * Every live fact, or every live fact of one declared type when {@code typeName} is not
     * {@code null}. {@code Q-3}: against an engine that cannot filter server-side, the shell
     * itself performs any pattern filtering over what this returns - this primitive only ever
     * enumerates, by type or not at all.
     */
    default List<FactSnapshot> facts(@Nullable String typeName) {
        return List.of();
    }

    /** One fact by the reference it was addressed by, if it is still live under this generation. */
    default Optional<FactSnapshot> fact(FactRef ref) {
        return Optional.empty();
    }

    /** Every compiled rule, never a query, as metadata. */
    default List<RuleDescriptor> rules() {
        return List.of();
    }

    /** Every named query, as metadata. */
    default List<QueryDescriptor> queries() {
        return List.of();
    }

    /** Every declared global, as metadata - never its assigned value. */
    default List<GlobalDescriptor> globals() {
        return List.of();
    }

    /**
     * Runs the named query with the given arguments, exact - {@code Q-3}'s one genuinely
     * read-only ad-hoc read, since a named query writes nothing to the rule base.
     */
    default Optional<QueryResultSet> runQuery(String name, List<String> arguments) {
        return Optional.empty();
    }

    /** Every activation on the agenda, not yet fired. */
    default List<PendingActivation> pendingActivations() {
        return List.of();
    }

    /**
     * The verbatim source of the snippet named by {@code snippetId}, if this engine can supply
     * one ({@code Q-6}: a service built under the executable model carries no DRL at all, and
     * answers unsupported here rather than fabricating something).
     */
    default Optional<String> sourceOf(int snippetId) {
        return Optional.empty();
    }

    /**
     * Constructs a fact from {@code expression} and inserts it, answering the reference it was
     * assigned and its fields already rendered - the same shape {@link #update} answers with, so
     * a caller reporting what it just inserted never needs a second call to {@link #fact} for it.
     * {@code expression} is the author's own value text (e.g. {@code Person(name="Ann",
     * age=30)}) - construction against session classes is this engine's own business, never
     * something a caller above this boundary performs itself.
     */
    default Optional<FactSnapshot> insert(String expression) {
        return Optional.empty();
    }

    /**
     * Replaces the fact {@code ref} addresses with one constructed from {@code expression}.
     * Empty both for this primitive being unsupported and for {@code expression} constructing a
     * value equal, field for field, to the fact's current one - a no-op is deliberately never
     * distinguished from "unsupported" here, the same way {@link #delete} answers {@code false}
     * for either "not live" or "unsupported": an implementation that supports updates never
     * notifies the engine of a change that is not one, so nothing is lost by a caller that
     * checked {@link #supports(Primitive)} first treating the two the same.
     */
    default Optional<FactSnapshot> update(FactRef ref, String expression) {
        return Optional.empty();
    }

    /** Retracts the fact {@code ref} addresses. {@code false} for a reference no longer live. */
    default boolean delete(FactRef ref) {
        return false;
    }

    /**
     * Fires pending activations. {@code bound} is the maximum number to fire, or {@code -1} for
     * unbounded - the same sentinel {@code AgendaInspector.Bound} already uses locally.
     */
    default Optional<FireReport> fire(int bound) {
        return Optional.empty();
    }

    /**
     * Fires only the activations belonging to {@code group}, draining it live - never touching
     * whatever the focus stack holds beneath it once {@code group} empties, since the engine's
     * public agenda interface exposes no way to ask whether a group is still active. Also
     * answers empty when no rule declares {@code group} at all - indistinguishable, by design,
     * from this primitive being unsupported; {@code /fire --agenda-group} reports both the same
     * way, "nothing fires," since neither leaves anything for the author to act on differently.
     */
    default Optional<FireReport> fireAgendaGroup(String group) {
        return Optional.empty();
    }

    /**
     * Installs {@code source} as the snippet named by {@code snippetId} - a fresh definition or a
     * redefinition of one already installed under that id, whichever this call turns out to be is
     * this engine's own concern to detect. An empty list means installed cleanly; a non-empty one
     * names every diagnostic, and nothing was installed ({@code C-5}: a clean build result alone
     * never means a snippet compiled without also checking this).
     */
    default List<BuildFailure> install(int snippetId, String source) {
        return List.of();
    }

    /** Removes the snippet named by {@code snippetId}. An empty list means removed cleanly. */
    default List<BuildFailure> remove(int snippetId) {
        return List.of();
    }

    /** Assigns {@code expression}'s value to the global {@code name}, answering it rendered. */
    default Optional<String> setGlobal(String name, String expression) {
        return Optional.empty();
    }

    /**
     * {@code M24 T-4}'s {@code d-await}: blocks until {@code trigger} is reached or {@code
     * deadline} elapses. On {@link AwaitResult#TRIGGERED} the target is held - a connector that
     * offers this primitive is expected to let every other primitive called before {@link
     * #resume()} reuse that same hold rather than arming a second one, the way {@code
     * JdiAttachment}'s own held-park mode does - so the shell can run an ordinary action list
     * against it before releasing it. The caller must call {@link #resume()} exactly once
     * afterward regardless of the result, from its own {@code finally} - unconditional and
     * idempotent, since a connector cannot own the action list (made of shell commands, which
     * this module knows nothing about) and the shell cannot own the trigger (transport-specific).
     *
     * <p>Declines by answering {@link AwaitResult#NOT_TRIGGERED} immediately, indistinguishable
     * to a caller that skipped {@link #supports(Primitive)} from "waited the whole deadline and
     * nothing happened" - the same convention every other primitive here already follows.
     */
    default AwaitResult await(OperationBoundary trigger, Duration deadline) {
        return AwaitResult.NOT_TRIGGERED;
    }

    /**
     * Releases whatever {@link #await} is currently holding. Unconditional and idempotent -
     * always safe to call, including when nothing is held (a declined or already-resumed
     * {@link #await}), exactly the discipline {@link #close()} already asks of a connector for
     * "nothing of my own to release."
     */
    default void resume() {
    }

    /**
     * Asks whatever wait this engine is currently doing on the caller's behalf to give up, from
     * another thread - {@code M24} {@code T-2} of {@code docs/tasks/M24/waiting-and-watching.adoc}:
     * {@code Shell.haltFiring()}'s own Ctrl-C path for an attached session, alongside the local
     * path's {@code KieSession.halt()}. No primitive here for it, since there is nothing to
     * declare capability about - a transport with no notion of waiting simply has nothing to
     * cancel, and this default's silent no-op says exactly that, the same convention {@link
     * #close()} already follows for "nothing of my own to release."
     */
    default void cancel() {
    }

    /** An engine's own name and the engine generation it currently mints {@link FactRef}s under. */
    record Description(String engineName, long engineGeneration) {}

    /**
     * Releases whatever this engine holds open - a live connection to a service, most likely
     * ({@code C-21}'s discipline extended across a process boundary, {@code T-7} of {@code
     * docs/tasks/M18/us-42-us-43.adoc}: closing an attachment must release the connection).
     * Declines by doing nothing, like every other primitive here - a local engine has nothing of
     * its own to release through this interface, since its {@code RuleBase}'s own disposal is
     * {@code Shell}'s business, not this boundary's.
     */
    default void close() {
    }
}
