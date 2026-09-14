package dev.kierat.drlshell.jdi;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import com.sun.jdi.Bootstrap;
import com.sun.jdi.BooleanValue;
import com.sun.jdi.Field;
import com.sun.jdi.IncompatibleThreadStateException;
import com.sun.jdi.IntegerValue;
import com.sun.jdi.ObjectReference;
import com.sun.jdi.ReferenceType;
import com.sun.jdi.ThreadReference;
import com.sun.jdi.VMDisconnectedException;
import com.sun.jdi.Value;
import com.sun.jdi.VirtualMachine;
import com.sun.jdi.connect.AttachingConnector;
import com.sun.jdi.connect.Connector;
import com.sun.jdi.connect.IllegalConnectorArgumentsException;

import dev.kierat.drlshell.spi.EngineIdleException;
import dev.kierat.drlshell.spi.EngineUnavailableException;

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

    private static final Duration PREFLIGHT_PARK_TIMEOUT = Duration.ofSeconds(5);

    /** {@code d-bounds}: the default wait for a quiescent instant - never unbounded. */
    public static final Duration DEFAULT_PARK_TIMEOUT = Duration.ofMillis(2000);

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
    private final long generation;

    private JdiAttachment(VirtualMachine vm, ReferenceType sessionType, ObjectReference sessionInstance,
            Park park) {
        this.vm = vm;
        this.sessionType = sessionType;
        this.sessionInstance = sessionInstance;
        this.park = park;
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
            Park park = new Park(vm, sessionType, sessionInstance);

            PreflightCheck preflight = park.run(PREFLIGHT_PARK_TIMEOUT,
                    thread -> checkPreflight(sessionInstance, thread));
            if (!preflight.threadSafe()) {
                vm.dispose();
                return new AttachOutcome.Refused(
                        "the session reports isThreadSafe()=false; opCounter is not maintained and the "
                                + "quiescent-instant this machinery relies on would be meaningless");
            }
            // The heap scan (instances(), above) and the funnel thread's own live view of "this"
            // (read from the very park just run, for free) must name the identical object. They
            // can legitimately disagree if the target disposed this session and created another
            // in the narrow window between the two - a real TOCTOU, not a hypothetical one, since
            // instances() alone measures tens of milliseconds and the preflight park can wait up
            // to PREFLIGHT_PARK_TIMEOUT. Trusting the heap-scanned reference anyway would silently
            // attach to a session already gone.
            if (!sessionInstance.equals(preflight.observedFromFrame())) {
                vm.dispose();
                return new AttachOutcome.Refused(
                        "the session changed identity while attaching - found one instance, but the "
                                + "funnel thread was already operating on a different one by the time "
                                + "preflight ran; attach again to pick up whichever is current");
            }

            return new AttachOutcome.Attached(new JdiAttachment(vm, sessionType, sessionInstance, park));
        } catch (EngineIdleException e) {
            vm.dispose();
            return new AttachOutcome.Refused("the service never quiesced during preflight: " + e.getMessage());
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

    /** {@code isThreadSafe()}'s own answer, plus a free look at what {@code this} the parked thread actually holds. */
    private record PreflightCheck(boolean threadSafe, ObjectReference observedFromFrame) {}

    private static PreflightCheck checkPreflight(ObjectReference sessionInstance, ThreadReference thread) {
        boolean threadSafe = invokeIsThreadSafe(sessionInstance, thread);
        // Structural - no invocation, no extra round trip beyond what the park already paid for.
        // This is genuinely "the session", not an assumption: the class filter that got us this
        // thread is scoped to the concrete session class, and its own endOperation is a real
        // override, not merely inherited from ReteEvaluator's empty default, so `this` can only
        // ever be a live instance of that class.
        ObjectReference observed = frameThisObject(thread);
        return new PreflightCheck(threadSafe, observed);
    }

    private static boolean invokeIsThreadSafe(ObjectReference sessionInstance, ThreadReference thread) {
        Value result = JdiInvoke.invokeNoArg(sessionInstance, thread, DroolsInternals.IS_THREAD_SAFE_METHOD);
        return result instanceof BooleanValue booleanValue && booleanValue.value();
    }

    private static ObjectReference frameThisObject(ThreadReference thread) {
        try {
            return thread.frame(0).thisObject();
        } catch (IncompatibleThreadStateException e) {
            throw new IllegalStateException(
                    "could not read the parked thread's own suspended frame", e);
        }
    }

    /**
     * The one entry point every read/write primitive parks through ({@code d-park}). {@code
     * work} runs against the suspended session thread and may invoke as many times as it needs
     * ({@code d-batch}) before returning; every {@link VMDisconnectedException} it lets escape,
     * and every one this call itself hits while waiting, becomes {@link EngineUnavailableException}
     * rather than a raw JDI type crossing this module's own boundary.
     */
    <T> T park(Duration waitBound, Park.ParkedWork<T> work) {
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
    <T> T frozenAtQuiescence(Duration waitBound, FrozenWork<T> work) {
        long deadlineNanos = System.nanoTime() + waitBound.toNanos();
        while (true) {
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

    private static void sleepBriefly(Duration duration) {
        try {
            Thread.sleep(duration.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new EngineIdleException("interrupted while waiting for a quiescent instant while frozen");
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
        try {
            vm.dispose();
        } catch (VMDisconnectedException e) {
            // already gone - closing an attachment to a target that died first is not a failure
        }
    }
}
