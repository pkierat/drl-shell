package dev.kierat.drlshell.jdi;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import com.sun.jdi.Bootstrap;
import com.sun.jdi.BooleanValue;
import com.sun.jdi.Field;
import com.sun.jdi.IntegerValue;
import com.sun.jdi.ObjectReference;
import com.sun.jdi.ReferenceType;
import com.sun.jdi.VMDisconnectedException;
import com.sun.jdi.VirtualMachine;
import com.sun.jdi.connect.AttachingConnector;
import com.sun.jdi.connect.Connector;
import com.sun.jdi.connect.IllegalConnectorArgumentsException;

import org.jspecify.annotations.Nullable;

import dev.kierat.drlshell.spi.AwaitResult;
import dev.kierat.drlshell.spi.EngineCancelledException;
import dev.kierat.drlshell.spi.EngineIdleException;
import dev.kierat.drlshell.spi.EngineUnavailableException;
import dev.kierat.drlshell.spi.OperationBoundary;

/**
 * {@code T-2} of {@code docs/tasks/M20/jdi-machinery.adoc}: the transport's two ends, opened and
 * lost, both ordinary named results. {@link #attach} connects over {@code com.sun.jdi.SocketAttach}
 * and runs the preflight every later task depends on before it ever hands back a usable
 * attachment - a target can be attachable and still useless in ways worth refusing up front
 * rather than failing confusingly three commands later.
 *
 * <p><b>{@code T-4}:</b> {@link #park} is the one entry point every read/write primitive built on
 * this class uses to reach a quiescent instant ({@code d-park}) - the same {@link Park} the
 * preflight's own {@code isThreadSafe()} check uses, constructed once, right after the session is
 * located and before {@link #attach} even knows whether the attachment will succeed.
 */
public final class JdiAttachment implements AutoCloseable {

    /** {@code d-bounds}: the default wait for a quiescent instant - never unbounded. */
    public static final Duration DEFAULT_PARK_TIMEOUT = Duration.ofMillis(2000);

    /**
     * The bound for a read that has somewhere to go when the park fails - {@code d-order}'s own
     * park-then-frozen fallback ({@code JdiEngine.facts}/{@code fact}/{@code globals}).
     *
     * <p><b>Why it is not {@link #DEFAULT_PARK_TIMEOUT}.</b> For those reads the park's timeout is
     * not an answer, it is a detour: against an idle service the whole bound elapses before the
     * frozen read that was always going to succeed even starts, so every read of a stopped service
     * costs two seconds of nothing. A working service offers a park in 6.8-7.8 ms ({@code Q-1}),
     * so this is two orders of magnitude of headroom over the case it is protecting - and the
     * service that misses it is, by construction, one a frozen read serves better anyway
     * ({@code Q-20}: a frozen read is <em>more</em> consistent than the park it falls back from,
     * measured safe against a busy target over twenty reads with no invariant violation).
     *
     * <p>Every primitive with no fallback - every write, and {@code pendingActivations} - keeps
     * {@link #DEFAULT_PARK_TIMEOUT}, because there the timeout genuinely is the answer.
     */
    public static final Duration FALLBACK_PARK_TIMEOUT = Duration.ofMillis(250);

    /**
     * {@code d-ids}' own generation source - measured, not assumed: {@code
     * ObjectReference.uniqueID()} is unique only <em>within</em> one target VM, not across
     * separate VM instances, so two independent fixture processes minted the identical session
     * uniqueID in the IT this class's own T-7 test first wrote, defeating the staleness check
     * entirely. A generation is minted here instead, locally, once per successful {@link #attach}
     * - guaranteed distinct for every attachment this process ever makes, regardless of what the
     * target's own object ids happen to be.
     */
    private static final java.util.concurrent.atomic.AtomicLong NEXT_GENERATION =
            new java.util.concurrent.atomic.AtomicLong(1);

    private final VirtualMachine vm;
    private final ReferenceType sessionType;
    private final ObjectReference sessionInstance;
    private final Park park;
    private final BoundaryWatch boundaryWatch;
    private final long generation;

    /**
     * Shared with this attachment's own {@link Park}, which is built before the attachment exists
     * and so cannot read it back off one - see {@link #requestCancellation()} for why the flag is
     * explicit rather than {@code Thread.interrupt()}.
     */
    private final AtomicBoolean cancellationRequested;

    /**
     * {@code M24 T-5}'s {@code d-held}/{@code d-budget}: guards {@link #held} and the watchdog
     * task together, so a park that finds a hold and reuses it ({@link #park}) can never race the
     * hold-budget watchdog releasing the identical hold out from under it - each holds this lock
     * for the whole of its own critical section, never released mid-operation.
     */
    private final Object holdLock = new Object();
    private BoundaryWatch.@Nullable Held held;
    private @Nullable ScheduledFuture<?> holdBudgetTask;

    /**
     * {@code d-budget}: "generous... 5 s" - one background thread, shared by every hold this
     * attachment ever takes (never more than one at a time, {@code D-7}'s single-threaded shell
     * guarantees that), created lazily so an attachment that never calls {@link #awaitBoundary}
     * never starts a thread it does not need.
     */
    private static final Duration HOLD_BUDGET = Duration.ofSeconds(5);
    private @Nullable ScheduledExecutorService watchdogExecutor;

    private JdiAttachment(VirtualMachine vm, ReferenceType sessionType, ObjectReference sessionInstance,
            Park park, BoundaryWatch boundaryWatch, AtomicBoolean cancellationRequested) {
        this.vm = vm;
        this.sessionType = sessionType;
        this.sessionInstance = sessionInstance;
        this.park = park;
        this.boundaryWatch = boundaryWatch;
        this.cancellationRequested = cancellationRequested;
        this.generation = NEXT_GENERATION.getAndIncrement();
    }

    /**
     * Attaches to {@code host:port} and runs the whole preflight: {@code canBeModified},
     * {@code canGetInstanceInfo}, the session class is loaded, exactly one instance exists, and
     * it reports {@code isThreadSafe()}. Every refusal disposes the connection before answering -
     * a {@link AttachOutcome.Refused} never leaves a connection open behind it.
     */
    public static AttachOutcome attach(String host, int port, Duration connectTimeout) {
        VirtualMachine vm;
        try {
            vm = connectSocket(host, port, connectTimeout);
        } catch (IOException | IllegalConnectorArgumentsException e) {
            return new AttachOutcome.Refused("could not connect to " + host + ":" + port + ": " + e.getMessage());
        }

        try {
            if (!vm.canBeModified()) {
                vm.dispose();
                return new AttachOutcome.Refused(
                        "the connection to " + host + ":" + port + " is read-only (canBeModified=false); "
                                + "no invocation is possible at all");
            }
            if (!vm.canGetInstanceInfo()) {
                vm.dispose();
                return new AttachOutcome.Refused(
                        "the connection to " + host + ":" + port + " cannot enumerate instances "
                                + "(canGetInstanceInfo=false); the session cannot be located");
            }

            List<ReferenceType> classes = vm.classesByName(DroolsInternals.SESSION_CLASS);
            if (classes.isEmpty()) {
                vm.dispose();
                return new AttachOutcome.Refused(
                        "the target has no loaded class " + DroolsInternals.SESSION_CLASS);
            }
            ReferenceType sessionType = classes.get(0);

            List<ObjectReference> instances = sessionType.instances(0);
            if (instances.size() != 1) {
                vm.dispose();
                return new AttachOutcome.Refused("expected exactly one " + DroolsInternals.SESSION_CLASS
                        + " instance, found " + instances.size());
            }
            ObjectReference sessionInstance = instances.get(0);
            AtomicBoolean cancellationRequested = new AtomicBoolean();
            Park park = new Park(vm, sessionType, sessionInstance, cancellationRequested::get);
            BoundaryWatch boundaryWatch = new BoundaryWatch(vm, sessionType, sessionInstance);

            PreflightCheck preflight = runPreflightFrozen(vm, sessionType, sessionInstance);
            if (!preflight.threadSafe()) {
                vm.dispose();
                return new AttachOutcome.Refused(
                        "the session reports isThreadSafe()=false; opCounter is not maintained and the "
                                + "quiescent-instant this machinery relies on would be meaningless");
            }
            // The heap scan (instances(), above) and this identical scan, re-run while the whole
            // target is suspended, must name the identical object. Under a full suspension there
            // is no window for the target to swap sessions between the two - unlike a park, which
            // only ever held one thread - but the two scans are still not the same JDWP round
            // trip, and the target disposing this session in the (short) gap before vm.suspend()
            // took effect is real, not hypothetical. Trusting the first scan anyway would
            // silently attach to a session already gone.
            if (!sessionInstance.equals(preflight.reconfirmedInstance())) {
                vm.dispose();
                return new AttachOutcome.Refused(
                        "the session changed identity while attaching - found one instance, but a "
                                + "second look while frozen found a different one (or none); attach again "
                                + "to pick up whichever is current");
            }

            return new AttachOutcome.Attached(
                    new JdiAttachment(vm, sessionType, sessionInstance, park, boundaryWatch, cancellationRequested));
        } catch (VMDisconnectedException e) {
            return new AttachOutcome.Refused("the target disconnected during preflight: " + e.getMessage());
        }
    }

    private static VirtualMachine connectSocket(String host, int port, Duration connectTimeout)
            throws IOException, IllegalConnectorArgumentsException {
        AttachingConnector connector = Bootstrap.virtualMachineManager().attachingConnectors().stream()
                .filter(c -> "com.sun.jdi.SocketAttach".equals(c.name()))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("no com.sun.jdi.SocketAttach connector registered"));
        Map<String, Connector.Argument> args = connector.defaultArguments();
        args.get("hostname").setValue(host);
        args.get("port").setValue(String.valueOf(port));
        args.get("timeout").setValue(String.valueOf(connectTimeout.toMillis()));
        return connector.attach(args);
    }

    /** {@code threadSafe}'s own answer, plus a second look at the session while frozen ({@code d-preflight}). */
    private record PreflightCheck(boolean threadSafe, @Nullable ObjectReference reconfirmedInstance) {}

    /**
     * {@code M21} / {@code d-preflight} (T-5): the whole preflight, structural - {@code
     * threadSafe} read off {@code session.ruleSessionConfig} with no invocation, and the TOCTOU
     * re-scan run while every thread in the target is frozen, so there is no window for the
     * target to swap sessions between the two reads. {@code attach} contains no park at all;
     * this is what makes an already-idle service attachable rather than refused.
     */
    private static PreflightCheck runPreflightFrozen(VirtualMachine vm, ReferenceType sessionType,
            ObjectReference sessionInstance) {
        vm.suspend();
        try {
            boolean threadSafe = readThreadSafeStructurally(sessionInstance);
            List<ObjectReference> reconfirmed = sessionType.instances(0);
            ObjectReference reconfirmedInstance = reconfirmed.size() == 1 ? reconfirmed.get(0) : null;
            return new PreflightCheck(threadSafe, reconfirmedInstance);
        } finally {
            vm.resume();
        }
    }

    private static boolean readThreadSafeStructurally(ObjectReference sessionInstance) {
        Field configField = sessionInstance.referenceType().fieldByName(DroolsInternals.RULE_SESSION_CONFIG_FIELD);
        ObjectReference config = (ObjectReference) sessionInstance.getValue(configField);
        Field threadSafeField = config.referenceType().fieldByName(DroolsInternals.THREAD_SAFE_FIELD);
        return ((BooleanValue) config.getValue(threadSafeField)).value();
    }

    /**
     * The one entry point every read/write primitive parks through ({@code d-park}). {@code
     * work} runs against the suspended session thread and may invoke as many times as it needs
     * ({@code d-batch}) before returning; every {@link VMDisconnectedException} it lets escape,
     * and every one this call itself hits while waiting, becomes {@link EngineUnavailableException}
     * rather than a raw JDI type crossing this module's own boundary.
     *
     * <p><b>{@code M24 T-5} / {@code d-held}:</b> when {@link #awaitBoundary} currently has a
     * target held, this reuses that identical suspension instead of arming a second one - never
     * a timeout, since the thread is already suspended. Run entirely inside {@link #holdLock},
     * the same lock the hold-budget watchdog takes to release a hold - so a park reusing a hold
     * can never race the watchdog releasing that same hold out from under it.
     */
    <T> T park(Duration waitBound, Park.ParkedWork<T> work) {
        // Cleared once per command, here, so a cancellation nobody consumed cannot kill the next
        // command instead of the one it was aimed at. Every read reaches this before it can reach
        // frozenAtQuiescence (d-order), so one clear per command covers both paths.
        cancellationRequested.set(false);
        synchronized (holdLock) {
            if (held != null) {
                return work.run(held.thread());
            }
        }
        try {
            return park.run(waitBound, work);
        } catch (VMDisconnectedException e) {
            throw new EngineUnavailableException("the target disconnected: " + e.getMessage(), e);
        }
    }

    <T> T park(Park.ParkedWork<T> work) {
        return park(DEFAULT_PARK_TIMEOUT, work);
    }

    /**
     * Asks whatever wait is in progress on this attachment to give up, from another thread -
     * a Ctrl-C handler, typically, which never runs on the thread doing the waiting.
     *
     * <p><b>Why this exists rather than {@code Thread.interrupt()}.</b> Measured, and both halves
     * are pinned by {@code CancellationIT}: {@code EventQueue.remove} does not throw {@link
     * InterruptedException} when the waiting thread's flag is already set, and JDI silently
     * <em>clears</em> that flag on any call that round-trips to the target. Interruption is
     * simply not a cancellation mechanism on this transport, so the transport owns an explicit
     * one. The flag is consumed by the next {@link #park}, so a cancellation that arrives with
     * nothing waiting is discarded rather than saved up for a later command.
     */
    public void requestCancellation() {
        cancellationRequested.set(true);
    }

    /**
     * {@code M24 T-5}'s {@code d-await} / {@code d-held}: waits up to {@code deadline} for
     * {@code trigger}, and on {@link AwaitResult#TRIGGERED} leaves the target held - every
     * {@link #park} call made before {@link #resumeHeld()} reuses that identical suspension. A
     * hold-budget watchdog is armed the instant this returns triggered, so a caller that never
     * calls {@link #resumeHeld()} at all still cannot hold the target past {@link #HOLD_BUDGET}
     * ({@code d-budget}: "protecting the target beats completing the list").
     */
    AwaitResult awaitBoundary(OperationBoundary.OperationType type, Duration deadline) {
        cancellationRequested.set(false);
        var matched = boundaryWatch.awaitTrigger(type, deadline, cancellationRequested::get);
        if (matched.isEmpty()) {
            return AwaitResult.NOT_TRIGGERED;
        }
        synchronized (holdLock) {
            held = matched.get();
            holdBudgetTask = watchdogExecutor().schedule(
                    this::releaseHeldByWatchdog, HOLD_BUDGET.toMillis(), TimeUnit.MILLISECONDS);
        }
        return AwaitResult.TRIGGERED;
    }

    /**
     * Releases whatever {@link #awaitBoundary} is currently holding - unconditional and
     * idempotent, called from the shell's own {@code finally} regardless of the action list's
     * own outcome, the identical containment discipline {@link Park} and {@link #frozen} already
     * follow one level down: a leaked hold has no diagnostic and stops the service permanently.
     */
    void resumeHeld() {
        synchronized (holdLock) {
            cancelHoldBudgetTaskLocked();
            releaseHeldLocked();
        }
    }

    /** The watchdog's own release path - {@code d-budget}'s "released the moment the budget expires." */
    private void releaseHeldByWatchdog() {
        synchronized (holdLock) {
            holdBudgetTask = null;
            releaseHeldLocked();
        }
    }

    /** Caller must hold {@link #holdLock}. */
    private void cancelHoldBudgetTaskLocked() {
        if (holdBudgetTask != null) {
            holdBudgetTask.cancel(false);
            holdBudgetTask = null;
        }
    }

    /** Caller must hold {@link #holdLock}. */
    private void releaseHeldLocked() {
        if (held != null) {
            held.release();
            held = null;
        }
    }

    /** Whether {@link #awaitBoundary} currently has the target held - {@code JdiEngine}'s own visibility, for tests. */
    boolean isHolding() {
        synchronized (holdLock) {
            return held != null;
        }
    }

    private synchronized ScheduledExecutorService watchdogExecutor() {
        if (watchdogExecutor == null) {
            watchdogExecutor = Executors.newSingleThreadScheduledExecutor(daemonThreadFactory());
        }
        return watchdogExecutor;
    }

    private static ThreadFactory daemonThreadFactory() {
        return runnable -> {
            Thread thread = new Thread(runnable, "drlshell-jdi-hold-budget-watchdog");
            thread.setDaemon(true);
            return thread;
        };
    }

    /**
     * {@code M21} / {@code d-freeze} (T-2): the frozen read's own entry point, one sibling to
     * {@link #park} with the identical release discipline - {@code vm.suspend()}, the work, {@code
     * vm.resume()} on every path including a thrown one. {@code work} takes no thread and invokes
     * nothing: everything a frozen read does is a field walk, and {@link JdiInvoke#invoke} would
     * throw against a fully suspended target anyway ({@code d-nowrites} - there is no "suspend it
     * and ask" mode). Every {@link VMDisconnectedException} becomes {@link
     * EngineUnavailableException}, exactly as {@link #park} already maps it.
     */
    <T> T frozen(FrozenWork<T> work) {
        try {
            vm.suspend();
            try {
                return work.run();
            } finally {
                vm.resume();
            }
        } catch (VMDisconnectedException e) {
            throw new EngineUnavailableException("the target disconnected: " + e.getMessage(), e);
        }
    }

    /** The work one frozen read does - a field walk, against a fully suspended target. */
    @FunctionalInterface
    interface FrozenWork<T> {
        T run();
    }

    /** {@code d-quiescent}'s own default bound - the frozen path's own, never shared with park's. */
    static final Duration DEFAULT_FROZEN_QUIESCENCE_TIMEOUT = Duration.ofSeconds(2);

    private static final Duration FROZEN_RETRY_BACKOFF = Duration.ofMillis(5);

    /**
     * {@code M21} / {@code d-quiescent} (T-3): {@link #frozen}, plus the one precondition a walk
     * of the object store actually needs - {@code opCounter == 0}, read structurally, so that no
     * thread is left mid-operation while the store is walked. On a non-quiescent instant the
     * suspension is released ({@link #frozen}'s own {@code finally}) and retried after a short
     * backoff; exhausting {@code waitBound} raises {@link EngineIdleException} exactly as {@link
     * Park#run}'s own timeout does - a service too busy to offer a consistent frozen view is
     * reported, never waited on unboundedly.
     */
    <T> T frozenAtQuiescence(FrozenWork<T> work) {
        return frozenAtQuiescence(DEFAULT_FROZEN_QUIESCENCE_TIMEOUT, work);
    }

    <T> T frozenAtQuiescence(Duration waitBound, FrozenWork<T> work) {
        long deadlineNanos = System.nanoTime() + waitBound.toNanos();
        while (true) {
            // Checked before suspending, not only between retries: a read reached here after its
            // own park was cancelled must not go on to stop the world anyway. Deliberately not
            // cleared here - park() is what clears, once per command, so a cancellation arriving
            // during the park-to-frozen handover in JdiEngine.facts is still honoured.
            if (cancellationRequested.get()) {
                throw new EngineCancelledException("the wait for a quiescent instant while frozen was cancelled");
            }
            QuiescentAttempt<T> attempt = frozen(() -> attemptAtQuiescence(work));
            if (attempt.quiescent()) {
                return attempt.result();
            }
            if (System.nanoTime() >= deadlineNanos) {
                throw new EngineIdleException("no quiescent instant observed within " + waitBound
                        + " while frozen - the service is too busy for a consistent frozen read");
            }
            sleepBriefly(FROZEN_RETRY_BACKOFF);
        }
    }

    private <T> QuiescentAttempt<T> attemptAtQuiescence(FrozenWork<T> work) {
        if (!isGenuinelyQuiescentWhileFrozen()) {
            return new QuiescentAttempt<>(false, null);
        }
        return new QuiescentAttempt<>(true, work.run());
    }

    /**
     * {@code opCounter} read structurally, the identical field {@link Park#isGenuinelyQuiescent}
     * reads at a matching event - independently here, since a frozen read has no event to read it
     * at, only a wall-clock instant. {@code 0} means no thread is inside a bracketed session
     * operation; the store cannot change while every thread in the target is suspended, so this
     * one read is the whole precondition.
     */
    private boolean isGenuinelyQuiescentWhileFrozen() {
        Field opCounterField = sessionType.fieldByName(DroolsInternals.OP_COUNTER_FIELD);
        ObjectReference atomicInteger = (ObjectReference) sessionInstance.getValue(opCounterField);
        Field valueField = atomicInteger.referenceType().fieldByName("value");
        return ((IntegerValue) atomicInteger.getValue(valueField)).value() == 0;
    }

    private record QuiescentAttempt<T>(boolean quiescent, T result) {}

    /**
     * A cancellation, never {@link EngineIdleException} - the same distinction {@link
     * Park#waitForEvents} draws, for the same reason: this retry loop is already <em>inside</em>
     * {@code d-order}'s fallback, and answering "idle" here would leave a cancelled read
     * retrying suspensions of the target it was asked to stop bothering.
     */
    private static void sleepBriefly(Duration duration) {
        try {
            Thread.sleep(duration.toMillis());
        } catch (InterruptedException e) {
            throw new EngineCancelledException("the wait for a quiescent instant while frozen was cancelled");
        }
    }

    /**
     * A real round trip to the target - {@code Q-2}'s own structural walk, at the cheapest
     * granularity that still proves the connection is alive: re-counting instances of the
     * session class. Every {@code VMDisconnectedException} from here or anything built on this
     * class becomes {@link EngineUnavailableException} - the transport's own second named bound
     * ({@code d-bounds}).
     */
    public boolean stillHasExactlyOneSessionInstance() {
        try {
            return sessionType.instances(0).size() == 1;
        } catch (VMDisconnectedException e) {
            throw new EngineUnavailableException("the target disconnected: " + e.getMessage(), e);
        }
    }

    /**
     * The generation this attachment mints {@link dev.kierat.drlshell.spi.FactRef}s
     * under - {@code d-ids}, minted locally at construction (see {@link #NEXT_GENERATION}'s own
     * note for why the target's own object identity cannot be reused for this).
     */
    long generation() {
        return generation;
    }

    ReferenceType sessionType() {
        return sessionType;
    }

    ObjectReference sessionInstance() {
        return sessionInstance;
    }

    VirtualMachine virtualMachine() {
        return vm;
    }

    @Override
    public void close() {
        synchronized (holdLock) {
            cancelHoldBudgetTaskLocked();
            releaseHeldLocked();
        }
        if (watchdogExecutor != null) {
            watchdogExecutor.shutdownNow();
        }
        try {
            vm.dispose();
        } catch (VMDisconnectedException e) {
            // already gone - closing an attachment to a target that died first is not a failure
        }
    }
}
