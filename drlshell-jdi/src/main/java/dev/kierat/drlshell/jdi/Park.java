package dev.kierat.drlshell.jdi;

import java.time.Duration;

import com.sun.jdi.Field;
import com.sun.jdi.IntegerValue;
import com.sun.jdi.ObjectReference;
import com.sun.jdi.ReferenceType;
import com.sun.jdi.ThreadReference;
import com.sun.jdi.VirtualMachine;
import com.sun.jdi.event.Event;
import com.sun.jdi.event.EventQueue;
import com.sun.jdi.event.EventSet;
import com.sun.jdi.event.MethodExitEvent;
import com.sun.jdi.request.EventRequest;
import com.sun.jdi.request.EventRequestManager;
import com.sun.jdi.request.MethodExitRequest;

import dev.kierat.drlshell.spi.EngineIdleException;

/**
 * {@code T-4} / {@code d-park} of {@code docs/tasks/M20/jdi-machinery.adoc}: one
 * {@code MethodExitRequest} on {@code endOperation}, filtered to the session class, held
 * disabled except for the brief window one {@link #run} call needs. Everything expensive -
 * locating the session, resolving types/methods/fields, resolving object references - happens
 * outside {@link #run} entirely ({@code Q-1}: 43 ms for one {@code instances()} call against a
 * 1.5-11 ms budget); this class exists only to get to a quiescent instant and back.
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
 * <p><b>A matching event name and class are not enough - {@code opCounter} must also read 0.</b>
 * {@code endOperation} is declared as an empty {@code default} on {@code ReteEvaluator}, and
 * exactly two classes give it a real body: the session itself, and {@code
 * StatefulKnowledgeSessionForRHS} - the wrapper a rule's own consequence sees - whose own
 * override is a pure delegate (`delegate.endOperation(...)`). A consequence that calls back into
 * the session (an {@code insert}/{@code update}/{@code delete} from inside a {@code then} block)
 * therefore raises a <em>second</em>, nested exit of the identical method, on the identical
 * class, while the outer {@code fireAllRules} operation is still in progress -
 * {@code opCounter} reads something other than {@code 0} there, exactly the "entry, not exit"
 * shape {@code Q-18} names as unsafe. Never reachable by this module's own tests before a rule
 * with a real consequence existed to trigger it - {@link #isGenuinelyQuiescent} is what tells the
 * two apart, and a non-quiescent match is treated exactly like a non-match: the event is resumed
 * and the wait continues.
 */
final class Park {

    private final VirtualMachine vm;
    private final MethodExitRequest request;
    private final ObjectReference sessionInstance;
    private final Field opCounterField;

    Park(VirtualMachine vm, ReferenceType sessionType, ObjectReference sessionInstance) {
        this.vm = vm;
        this.sessionInstance = sessionInstance;
        EventRequestManager eventRequestManager = vm.eventRequestManager();
        this.request = eventRequestManager.createMethodExitRequest();
        this.request.addClassFilter(sessionType);
        this.request.setSuspendPolicy(EventRequest.SUSPEND_EVENT_THREAD);
        this.opCounterField = sessionType.fieldByName(DroolsInternals.OP_COUNTER_FIELD);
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
            request.disable();
        }
    }

    private <T> T waitAndRun(Duration waitBound, ParkedWork<T> work) {
        EventQueue queue = vm.eventQueue();
        long deadlineNanos = System.nanoTime() + waitBound.toNanos();
        while (true) {
            long remainingMillis = Duration.ofNanos(deadlineNanos - System.nanoTime()).toMillis();
            if (remainingMillis <= 0) {
                throw new EngineIdleException(
                        "no quiescent instant observed within " + waitBound + " - the service looks idle");
            }
            EventSet events = waitForEvents(queue, remainingMillis);
            if (events == null) {
                continue;
            }
            try {
                for (Event event : events) {
                    if (event instanceof MethodExitEvent exitEvent
                            && exitEvent.method().name().equals(DroolsInternals.END_OPERATION_METHOD)
                            && isGenuinelyQuiescent()) {
                        return runAtQuiescence(exitEvent.thread(), work);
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

    private static EventSet waitForEvents(EventQueue queue, long timeoutMillis) {
        try {
            return queue.remove(timeoutMillis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new EngineIdleException("interrupted while waiting for a quiescent instant");
        }
    }

    /** The work one park does, against the session's own thread, suspended for the duration. */
    @FunctionalInterface
    interface ParkedWork<T> {
        T run(ThreadReference thread);
    }
}
