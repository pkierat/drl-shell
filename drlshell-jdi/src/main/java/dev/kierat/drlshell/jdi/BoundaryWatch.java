package dev.kierat.drlshell.jdi;

import java.time.Duration;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BooleanSupplier;

import com.sun.jdi.AbsentInformationException;
import com.sun.jdi.Field;
import com.sun.jdi.IncompatibleThreadStateException;
import com.sun.jdi.IntegerValue;
import com.sun.jdi.Location;
import com.sun.jdi.Method;
import com.sun.jdi.ObjectReference;
import com.sun.jdi.ReferenceType;
import com.sun.jdi.StackFrame;
import com.sun.jdi.ThreadReference;
import com.sun.jdi.Value;
import com.sun.jdi.VirtualMachine;
import com.sun.jdi.event.BreakpointEvent;
import com.sun.jdi.event.Event;
import com.sun.jdi.event.EventQueue;
import com.sun.jdi.event.EventSet;
import com.sun.jdi.request.BreakpointRequest;
import com.sun.jdi.request.EventRequest;

import dev.kierat.drlshell.spi.EngineCancelledException;
import dev.kierat.drlshell.spi.OperationBoundary;

/**
 * {@code M24 T-5} of {@code docs/tasks/M24/waiting-and-watching.adoc}, {@code d-trigger}: one
 * instance-filtered {@code BreakpointRequest} at {@code endOperation}'s own last line location -
 * {@code Park}'s own instant, reached by a sibling mechanism rather than by extending {@code
 * Park} itself, the identical relationship {@code JdiAttachment.frozen} already has to {@code
 * park} ({@code M21}). "One breakpoint location catches all five operation types": the request
 * itself is unfiltered by type (JDI's own filters cannot express it), and every hit is read back
 * structurally - {@link StackFrame#getArgumentValues()}'s first argument, compared by object
 * identity against one of the five {@code InternalOperationType} constants, resolved once at
 * construction with no invocation at all.
 *
 * <p><b>A match is never resumed here - that is the whole point of "held".</b> Every other hit
 * (the wrong type, or the right type but not genuinely quiescent - a nested exit, {@code Park}'s
 * own class Javadoc explains why that matters) is resumed immediately so the target keeps running
 * normally while this waits for the one it wants.
 */
final class BoundaryWatch {

    private static final Duration CANCELLATION_CHECK = Duration.ofMillis(25);

    private final VirtualMachine vm;
    private final BreakpointRequest request;
    private final ObjectReference sessionInstance;
    private final Field opCounterField;
    private final Map<OperationBoundary.OperationType, ObjectReference> constantsByType;

    BoundaryWatch(VirtualMachine vm, ReferenceType sessionType, ObjectReference sessionInstance) {
        this.vm = vm;
        this.sessionInstance = sessionInstance;
        this.opCounterField = sessionType.fieldByName(DroolsInternals.OP_COUNTER_FIELD);
        this.request = vm.eventRequestManager().createBreakpointRequest(endOperationExitLocation(sessionType));
        this.request.addInstanceFilter(sessionInstance);
        this.request.setSuspendPolicy(EventRequest.SUSPEND_EVENT_THREAD);
        this.constantsByType = resolveOperationTypeConstants(vm);
    }

    /**
     * Waits up to {@code waitBound} for {@code wanted} to complete. On a match the returned
     * {@link Held} carries the matching {@link EventSet} <em>still suspended</em> - the caller
     * releases it later, through {@link Held#release()}, never through this class directly;
     * nothing here decides when "later" is. Empty means the bound elapsed with no match, and
     * nothing was left armed on the target.
     */
    Optional<Held> awaitTrigger(OperationBoundary.OperationType wanted, Duration waitBound, BooleanSupplier cancelled) {
        request.enable();
        boolean matched = false;
        try {
            EventQueue queue = vm.eventQueue();
            long deadlineNanos = System.nanoTime() + waitBound.toNanos();
            while (true) {
                if (cancelled.getAsBoolean()) {
                    throw new EngineCancelledException("the wait for an operation boundary was cancelled");
                }
                long remainingMillis = Duration.ofNanos(deadlineNanos - System.nanoTime()).toMillis();
                if (remainingMillis <= 0) {
                    return Optional.empty();
                }
                EventSet events = waitForEvents(queue, Math.min(remainingMillis, CANCELLATION_CHECK.toMillis()));
                if (events == null) {
                    continue;
                }
                ThreadReference matchedThread = null;
                for (Event event : events) {
                    if (event instanceof BreakpointEvent breakpointEvent
                            && isGenuinelyQuiescent() && matchesType(breakpointEvent, wanted)) {
                        matchedThread = breakpointEvent.thread();
                        break;
                    }
                }
                if (matchedThread == null) {
                    events.resume();
                    continue;
                }
                matched = true;
                return Optional.of(new Held(events, matchedThread));
            }
        } finally {
            request.disable();
            if (!matched) {
                drainAbandoned();
            }
        }
    }

    /**
     * One matched, still-suspended {@link EventSet} - {@code release()} is the only way this
     * class's own suspension is ever reversed, and it is idempotent-safe to call once, from
     * whichever of {@code JdiAttachment}'s two release paths (an explicit {@code resume()}, or
     * the hold-budget watchdog) gets there first.
     */
    record Held(EventSet events, ThreadReference thread) {
        void release() {
            events.resume();
        }
    }

    private boolean matchesType(BreakpointEvent event, OperationBoundary.OperationType wanted) {
        ObjectReference wantedConstant = constantsByType.get(wanted);
        try {
            StackFrame frame = event.thread().frame(0);
            List<Value> arguments = frame.getArgumentValues();
            if (arguments.isEmpty()) {
                return false;
            }
            return wantedConstant.equals(arguments.get(0));
        } catch (IncompatibleThreadStateException e) {
            // The thread this very event just suspended cannot be in an incompatible state -
            // defensive only, never reachable in practice.
            return false;
        }
    }

    /** {@code Park.isGenuinelyQuiescent}'s own read, independently - see that class for why this is not shared. */
    private boolean isGenuinelyQuiescent() {
        ObjectReference atomicInteger = (ObjectReference) sessionInstance.getValue(opCounterField);
        Field valueField = atomicInteger.referenceType().fieldByName("value");
        return ((IntegerValue) atomicInteger.getValue(valueField)).value() == 0;
    }

    /** {@code Park.endOperationExitLocation}'s own computation, independently - see that class for why. */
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
            throw new IllegalStateException(DroolsInternals.END_OPERATION_METHOD
                    + " carries no line information - the engine jar was built without debug info", e);
        }
        return locations.get(locations.size() - 1);
    }

    /**
     * Resolved once, with no invocation: each of the five constants is a static field on the
     * enum class itself, read structurally the identical way every other Drools-internal value
     * this module touches is.
     */
    private static Map<OperationBoundary.OperationType, ObjectReference> resolveOperationTypeConstants(
            VirtualMachine vm) {
        List<ReferenceType> types = vm.classesByName(DroolsInternals.INTERNAL_OPERATION_TYPE_CLASS);
        if (types.size() != 1) {
            throw new IllegalStateException("expected exactly one " + DroolsInternals.INTERNAL_OPERATION_TYPE_CLASS
                    + ", found " + types.size());
        }
        ReferenceType enumType = types.get(0);
        Map<OperationBoundary.OperationType, ObjectReference> byType = new EnumMap<>(OperationBoundary.OperationType.class);
        for (OperationBoundary.OperationType type : OperationBoundary.OperationType.values()) {
            Field field = enumType.fieldByName(type.name());
            if (field == null) {
                throw new IllegalStateException(DroolsInternals.INTERNAL_OPERATION_TYPE_CLASS
                        + " has no constant named " + type.name());
            }
            byType.put(type, (ObjectReference) enumType.getValue(field));
        }
        return byType;
    }

    private void drainAbandoned() {
        EventQueue queue = vm.eventQueue();
        while (true) {
            EventSet abandoned;
            try {
                abandoned = queue.remove(25);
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

    private static EventSet waitForEvents(EventQueue queue, long timeoutMillis) {
        try {
            return queue.remove(timeoutMillis);
        } catch (InterruptedException e) {
            throw new EngineCancelledException("the wait for an operation boundary was cancelled");
        }
    }
}
