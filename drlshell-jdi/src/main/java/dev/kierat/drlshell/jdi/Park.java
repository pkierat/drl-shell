package dev.kierat.drlshell.jdi;

import java.time.Duration;
import java.util.List;
import java.util.function.BooleanSupplier;

import com.sun.jdi.AbsentInformationException;
import com.sun.jdi.Field;
import com.sun.jdi.IntegerValue;
import com.sun.jdi.Location;
import com.sun.jdi.Method;
import com.sun.jdi.ObjectReference;
import com.sun.jdi.ReferenceType;
import com.sun.jdi.ThreadReference;
import com.sun.jdi.VirtualMachine;
import com.sun.jdi.event.BreakpointEvent;
import com.sun.jdi.event.Event;
import com.sun.jdi.event.EventQueue;
import com.sun.jdi.event.EventSet;
import com.sun.jdi.request.BreakpointRequest;
import com.sun.jdi.request.EventRequest;
import com.sun.jdi.request.EventRequestManager;

import dev.kierat.drlshell.spi.EngineCancelledException;
import dev.kierat.drlshell.spi.EngineIdleException;

/**
 * {@code M24} {@code T-1} of {@code docs/tasks/M24/waiting-and-watching.adoc}: one
 * instance-filtered {@code BreakpointRequest} at {@code endOperation}'s own last line location,
 * held disabled except for the brief window one {@link #run} call needs. Measured
 * ({@code ArmedRequestCostMeasurementIT}, folded into {@code docs/epic-g-engines-the-shell-does-not-own.adoc}'s
 * {@code Q-22} entry) at the same quiescent instant a class-filtered {@code MethodExitRequest}
 * caught - {@code opCounter} is already decremented there - but firing 8.4x less often and
 * retaining 94% of an ordinary service's throughput instead of 48%, since a breakpoint fires only
 * at its one location rather than on every exit of every method {@code
 * StatefulKnowledgeSessionImpl} has. Everything expensive - locating the session, resolving
 * types/methods/fields, resolving object references - happens outside {@link #run} entirely
 * ({@code Q-1}: 43 ms for one {@code instances()} call against a 1.5-11 ms budget); this class
 * exists only to get to a quiescent instant and back.
 *
 * <p><b>One park per command, released on every path, including a thrown one</b> - the
 * try/finally shape below is what "released" means: the request is disabled the instant this
 * method returns or throws, so the target runs completely free between commands. A request left
 * enabled between calls would suspend the target's own worker thread on its very next {@code
 * endOperation} exit with nobody polling the event queue to resume it - not an optimisation
 * gone wrong, a hang with no diagnostic ({@code Q-18}'s own measured trap).
 *
 * <p><b>The request is disabled again, a second time, before {@code work} runs</b> - not merely
 * relied upon to already be disabled - because {@code work} is exactly where {@link
 * com.sun.jdi.ObjectReference#invokeMethod} happens, and invoking with this request still armed
 * raises a nested exit event for the invoked method itself (it is a method of the same class),
 * suspending the invoking thread again with the call never returning. {@code work} may invoke as
 * many times as it needs against the one suspended {@code thread} it is handed - {@code d-batch}'s
 * own batching happens entirely inside one {@link #run} call, never by parking again per field.
 *
 * <p><b>Reaching this location is not enough - {@code opCounter} must also read 0.</b> {@code
 * endOperation} is declared as an empty {@code default} on {@code ReteEvaluator}, and exactly two
 * classes give it a real body: the session itself, and {@code StatefulKnowledgeSessionForRHS} -
 * the wrapper a rule's own consequence sees - whose own override is a pure delegate
 * (`delegate.endOperation(...)`). A consequence that calls back into the session (an {@code
 * insert}/{@code update}/{@code delete} from inside a {@code then} block) therefore reaches this
 * breakpoint a <em>second</em>, nested time, on the identical instance, while the outer {@code
 * fireAllRules} operation is still in progress - {@code opCounter} reads something other than
 * {@code 0} there, exactly the "entry, not exit" shape {@code Q-18} names as unsafe. Never
 * reachable by this module's own tests before a rule with a real consequence existed to trigger
 * it - {@link #isGenuinelyQuiescent} is what tells the two apart, and a non-quiescent hit is
 * treated exactly like a non-match: the event is resumed and the wait continues.
 */
final class Park {

    /**
     * How long to wait for an event already in flight when the wait ends - long enough to cover
     * a real network hop, not merely a loopback one. Paid by the shell, not by the service; see
     * {@link #disableAndReleaseAbandonedEvents()}.
     */
    private static final Duration DRAIN_PROBE = Duration.ofMillis(25);

    /**
     * How often a wait looks at the cancellation flag - the upper bound on how long a Ctrl-C
     * takes to be noticed. Short, because it is user-visible latency and costs nothing: each
     * slice that finds no event is a local timed wait on JDI's own queue, never a round trip.
     * It must also stay comfortably inside {@link JdiAttachment#FALLBACK_PARK_TIMEOUT}, or a
     * cancellation aimed at a read would arrive after that read's park had already given up.
     */
    private static final Duration CANCELLATION_CHECK = Duration.ofMillis(25);

    private final VirtualMachine vm;
    private final BreakpointRequest request;
    private final ObjectReference sessionInstance;
    private final Field opCounterField;
    private final BooleanSupplier cancelled;

    Park(VirtualMachine vm, ReferenceType sessionType, ObjectReference sessionInstance, BooleanSupplier cancelled) {
        this.vm = vm;
        this.sessionInstance = sessionInstance;
        this.cancelled = cancelled;
        EventRequestManager eventRequestManager = vm.eventRequestManager();
        this.request = eventRequestManager.createBreakpointRequest(endOperationExitLocation(sessionType));
        // Narrower than a class filter: this attachment cares about one session only, and every
        // other session (or none) in the target keeps running untouched by this request.
        this.request.addInstanceFilter(sessionInstance);
        this.request.setSuspendPolicy(EventRequest.SUSPEND_EVENT_THREAD);
        this.opCounterField = sessionType.fieldByName(DroolsInternals.OP_COUNTER_FIELD);
    }

    /**
     * {@code endOperation}'s own last line location - past the {@code opCounter} decrement, so a
     * breakpoint taken here reads quiescence identically to the method-exit event it replaces.
     * {@code endOperation} is declared as an empty {@code default} on {@code ReteEvaluator}; the
     * session's own concrete override is the one with a real body and real line locations.
     */
    private static Location endOperationExitLocation(ReferenceType sessionType) {
        Method endOperation = sessionType.methodsByName(DroolsInternals.END_OPERATION_METHOD).stream()
                .filter(method -> !method.isAbstract() && !method.isBridge())
                .findFirst()
                .orElseThrow(() -> new IllegalStateException(
                        "no concrete " + DroolsInternals.END_OPERATION_METHOD + " on " + sessionType.name()));
        List<Location> locations;
        try {
            locations = endOperation.allLineLocations();
        } catch (AbsentInformationException e) {
            // Not a hang or a silent refusal three commands later: a breakpoint needs a Location,
            // and a jar built without debug info has none to name. DroolsInternalsCharacterizationIT
            // pins that endOperation carries line information at all, the same discipline it
            // already applies to the class/method/field names themselves.
            throw new IllegalStateException(DroolsInternals.END_OPERATION_METHOD
                    + " carries no line information - the engine jar was built without debug info", e);
        }
        if (locations.isEmpty()) {
            throw new IllegalStateException(DroolsInternals.END_OPERATION_METHOD + " carries no line locations");
        }
        return locations.get(locations.size() - 1);
    }

    /**
     * Waits up to {@code waitBound} for a quiescent instant, then runs {@code work} against the
     * suspended thread. {@code waitBound}'s own default is the connector's business
     * ({@code d-bounds}: 2000 ms, never unbounded) - a quiet service never offers a park, so a
     * timeout here becomes {@link EngineIdleException} rather than a hang.
     */
    <T> T run(Duration waitBound, ParkedWork<T> work) {
        request.enable();
        try {
            return waitAndRun(waitBound, work);
        } finally {
            disableAndReleaseAbandonedEvents();
        }
    }

    /**
     * <b>Disabling the request is not enough: "disabled" is not "nothing is still suspended".</b>
     * Between the wait loop's last {@link EventQueue#remove(long)} returning and {@code disable()}
     * taking effect in the target, one more {@code endOperation} exit can be raised. With {@code
     * SUSPEND_EVENT_THREAD} that event suspends the service's own thread and lands in a queue
     * this park is about to stop reading - so the suspension is never released and <b>the service
     * stops, permanently, with no diagnostic on either side.</b> Measured, not reasoned:
     * {@code ParkTimeoutSuspensionIT} pins it, and {@code ArmedRequestCostMeasurementIT} is what
     * found it, by measuring zero units of work in the condition following an armed wait.
     *
     * <p>The timeout path is where it bites, because that is the only path that stops reading the
     * queue while the request is still armed - and a busy target is what reproduces it, since a
     * quiet one raises nothing to abandon.
     *
     * <p><b>This costs the shell, never the service.</b> Every set the wait loop pulled was
     * already resumed by its own {@code finally} before this runs, so the drain below extends
     * only this shell's own command latency, never the hold on the target's thread - which is why
     * {@link #DRAIN_PROBE} can be generous enough to cover socket latency to a real host rather
     * than only to {@code 127.0.0.1}. Once {@code disable()} has returned, the agent generates no
     * further events, so a probe that comes back empty means the queue is genuinely drained.
     */
    private void disableAndReleaseAbandonedEvents() {
        request.disable();
        EventQueue queue = vm.eventQueue();
        while (true) {
            EventSet abandoned;
            try {
                abandoned = queue.remove(DRAIN_PROBE.toMillis());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            if (abandoned == null) {
                return;
            }
            abandoned.resume();
        }
    }

    private <T> T waitAndRun(Duration waitBound, ParkedWork<T> work) {
        EventQueue queue = vm.eventQueue();
        long deadlineNanos = System.nanoTime() + waitBound.toNanos();
        while (true) {
            // An explicit flag, never Thread.interrupt(). Two things were measured on the way to
            // that (CancellationIT pins both). EventQueue.remove does not throw
            // InterruptedException when the calling thread's flag is already set - a park with
            // the flag set served out its whole 5 s bound and then reported the service idle. And
            // JDI *silently clears* the flag on any call that round-trips to the target
            // (allThreads(), getValue()), so a flag set before a park is usually gone by the time
            // the wait begins. Thread interruption is therefore not a cancellation mechanism for
            // anything reached through JDI, however standard it is everywhere else.
            if (cancelled.getAsBoolean()) {
                throw new EngineCancelledException("the wait for a quiescent instant was cancelled");
            }
            long remainingMillis = Duration.ofNanos(deadlineNanos - System.nanoTime()).toMillis();
            if (remainingMillis <= 0) {
                throw new EngineIdleException(
                        "no quiescent instant observed within " + waitBound + " - the service looks idle");
            }
            // Sliced, so the check above runs regularly rather than once per whole bound: a
            // single remove() for all the time remaining would leave a cancellation unnoticed
            // until the wait it was meant to cut short had elapsed anyway.
            EventSet events = waitForEvents(queue, Math.min(remainingMillis, CANCELLATION_CHECK.toMillis()));
            if (events == null) {
                continue;
            }
            try {
                for (Event event : events) {
                    if (event instanceof BreakpointEvent breakpointEvent && isGenuinelyQuiescent()) {
                        return runAtQuiescence(breakpointEvent.thread(), work);
                    }
                }
            } finally {
                events.resume();
            }
        }
    }

    /**
     * {@code opCounter} read structurally (no invocation, no suspension needed beyond what the
     * matching event already holds) - {@code 0} means the outermost operation genuinely finished;
     * anything else means this exit is nested inside one still in progress (the class Javadoc's
     * own note). {@code opCounter} is a {@code java.util.concurrent.atomic.AtomicInteger}, not a
     * raw {@code int} (measured in {@code d-pin}'s own characterization test), so reading it
     * needs one more hop into the boxed value - a JDK field name, not a Drools one, so it stays
     * local here rather than in {@link DroolsInternals}.
     */
    private boolean isGenuinelyQuiescent() {
        ObjectReference atomicInteger = (ObjectReference) sessionInstance.getValue(opCounterField);
        Field valueField = atomicInteger.referenceType().fieldByName("value");
        return ((IntegerValue) atomicInteger.getValue(valueField)).value() == 0;
    }

    private <T> T runAtQuiescence(ThreadReference thread, ParkedWork<T> work) {
        // Disabled here, a second time (run() already disables in its own finally on the way
        // out) - see the class-level note: work.run is where invocation happens, and an
        // invocation with this request still armed deadlocks against its own nested exit event.
        request.disable();
        return work.run(thread);
    }

    /**
     * The {@link InterruptedException} branch is kept even though this JDK's own {@code
     * EventQueue} was measured never to take it with a pre-set flag - a queue implementation that
     * does throw must land on the same answer as the flag check in {@link #waitAndRun}, not on
     * the opposite one. It is a cancellation either way, never {@link EngineIdleException}: the
     * two are opposite claims, and {@code JdiEngine.facts} treats only the latter as permission
     * to suspend the whole target ({@code d-order}).
     */
    private static EventSet waitForEvents(EventQueue queue, long timeoutMillis) {
        try {
            return queue.remove(timeoutMillis);
        } catch (InterruptedException e) {
            throw new EngineCancelledException("the wait for a quiescent instant was cancelled");
        }
    }

    /** The work one park does, against the session's own thread, suspended for the duration. */
    @FunctionalInterface
    interface ParkedWork<T> {
        T run(ThreadReference thread);
    }
}
