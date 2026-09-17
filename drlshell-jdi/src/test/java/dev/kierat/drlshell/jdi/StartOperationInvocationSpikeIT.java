package dev.kierat.drlshell.jdi;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

import com.sun.jdi.AbsentInformationException;
import com.sun.jdi.ClassType;
import com.sun.jdi.Field;
import com.sun.jdi.IntegerValue;
import com.sun.jdi.LongValue;
import com.sun.jdi.Location;
import com.sun.jdi.Method;
import com.sun.jdi.ObjectReference;
import com.sun.jdi.ReferenceType;
import com.sun.jdi.ThreadReference;
import com.sun.jdi.Value;
import com.sun.jdi.VirtualMachine;
import com.sun.jdi.event.BreakpointEvent;
import com.sun.jdi.event.Event;
import com.sun.jdi.event.EventQueue;
import com.sun.jdi.event.EventSet;
import com.sun.jdi.request.BreakpointRequest;
import com.sun.jdi.request.EventRequest;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import dev.kierat.drlshell.jdi.fixture.FixtureServiceHandle;

/**
 * {@code M24 T-8} of {@code docs/tasks/M24/waiting-and-watching.adoc}: {@code T-9}-of-{@code M20}'s
 * own spike, re-run one bracket deeper. That spike measured mutating invocation safe at {@code
 * endOperation}'s exit (park's own instant, {@code opCounter == 0}); this measures the identical
 * question at {@code startOperation}'s exit instead - {@code opCounter == 1}, <em>inside</em> an
 * operation another thread (here, the fixture's own worker) is still in the middle of. The
 * invocation this test performs is therefore genuinely re-entrant on the session: construct,
 * insert and fire, called from a thread the session itself considers "already inside an
 * operation."
 *
 * <p>A standalone rig, not {@link Park}/{@link BoundaryWatch}: neither one arms a breakpoint at
 * {@code startOperation} at all (only {@code T-8} needs to, and only to measure, never to ship
 * unconditionally) - see {@code DroolsInternals.START_OPERATION_METHOD}'s own note.
 *
 * <p><b>Outcome, recorded rather than asserted as a foregone conclusion</b> ({@code d-after-first}):
 * green here is what unblocks {@code --before}; red keeps the refusal already shipped in {@code
 * T-6}/{@code T-7} and this test records why, which the plan itself calls "a perfectly good
 * outcome for this task."
 */
@Timeout(value = 30, unit = TimeUnit.SECONDS)
class StartOperationInvocationSpikeIT {

    private static final String PERSON_CLASS = "fixture.Person";
    private static final int ROUNDS = 50;

    @Test
    void manyMutatingInvocationsAtStartOperationsExitLeaveNoLostOrTornState() throws Exception {
        int windowSize = 20;
        long activeForMillis = windowSize * 2L + 500;
        // tickWhenQuiescent=true, T-5/T-9's own precedent: past activeForMillis the fixture
        // keeps calling fireAllRules() on its own period forever, which keeps raising
        // startOperation(FIRE) for this test to catch, without ever again running
        // doOneUnitOfWork's own invariant check against facts this test inserts from outside.
        try (FixtureServiceHandle handle = FixtureServiceHandle.start(5, windowSize, activeForMillis, true)) {
            AttachOutcome outcome = JdiAttachment.attach("127.0.0.1", handle.port(), Duration.ofSeconds(10));
            assertThat(outcome).isInstanceOf(AttachOutcome.Attached.class);
            JdiAttachment attachment = ((AttachOutcome.Attached) outcome).attachment();
            try {
                sleepUninterruptibly(Duration.ofMillis(activeForMillis + 1500));

                VirtualMachine vm = attachment.virtualMachine();
                ReferenceType sessionType = attachment.sessionType();
                ObjectReference sessionInstance = attachment.sessionInstance();
                Field opCounterField = sessionType.fieldByName(DroolsInternals.OP_COUNTER_FIELD);

                BreakpointRequest request = vm.eventRequestManager()
                        .createBreakpointRequest(startOperationExitLocation(sessionType));
                request.addInstanceFilter(sessionInstance);
                request.setSuspendPolicy(EventRequest.SUSPEND_EVENT_THREAD);

                long startingCount = attachment.park(Duration.ofSeconds(5),
                        thread -> invokeGetFactCount(sessionInstance, thread));

                long totalHeldNanos = 0;
                for (int i = 1; i <= ROUNDS; i++) {
                    Result result = waitForStartOperationExit(vm, request, opCounterField, sessionInstance);
                    assertThat(result.opCounterAtCatch()).as("must be caught inside a bracket, round %d", i)
                            .isGreaterThanOrEqualTo(1);

                    long startNanos = System.nanoTime();
                    long factCount = insertOnePersonAndFire(vm, result.thread(), sessionInstance);
                    totalHeldNanos += System.nanoTime() - startNanos;

                    result.events().resume();

                    assertThat(factCount).as("fact count immediately after round %d's own insert+fire", i)
                            .isEqualTo(startingCount + i);
                }
                request.disable();

                long finalCount = attachment.park(Duration.ofSeconds(5),
                        thread -> invokeGetFactCount(sessionInstance, thread));
                assertThat(finalCount).as("fact count settles at exactly what this test itself inserted")
                        .isEqualTo(startingCount + ROUNDS);

                System.out.printf("M24 T-8 measurement: %d insert+fire rounds at startOperation's exit "
                        + "(opCounter>=1), mean hold %.2f ms%n", ROUNDS, (totalHeldNanos / (double) ROUNDS) / 1_000_000.0);
            } finally {
                attachment.close();
            }
            handle.stopAndAwaitReport();
            assertThat(handle.violations())
                    .as("the fixture's own self-checked invariant, across every round").isZero();
        }
    }

    private record Result(ThreadReference thread, EventSet events, int opCounterAtCatch) {
    }

    private static Result waitForStartOperationExit(VirtualMachine vm, BreakpointRequest request,
            Field opCounterField, ObjectReference sessionInstance) throws InterruptedException {
        request.enable();
        EventQueue queue = vm.eventQueue();
        while (true) {
            EventSet events = queue.remove(5000);
            if (events == null) {
                throw new IllegalStateException("no startOperation exit observed within 5 s");
            }
            for (Event event : events) {
                if (event instanceof BreakpointEvent breakpointEvent) {
                    int opCounter = readOpCounter(sessionInstance, opCounterField);
                    request.disable();
                    return new Result(breakpointEvent.thread(), events, opCounter);
                }
            }
            events.resume();
        }
    }

    private static int readOpCounter(ObjectReference sessionInstance, Field opCounterField) {
        ObjectReference atomicInteger = (ObjectReference) sessionInstance.getValue(opCounterField);
        Field valueField = atomicInteger.referenceType().fieldByName("value");
        return ((IntegerValue) atomicInteger.getValue(valueField)).value();
    }

    /** {@code Park.endOperationExitLocation}'s own computation, for {@code startOperation} instead. */
    private static Location startOperationExitLocation(ReferenceType sessionType) {
        Method startOperation = sessionType.methodsByName(DroolsInternals.START_OPERATION_METHOD).stream()
                .filter(method -> !method.isAbstract() && !method.isBridge())
                .findFirst()
                .orElseThrow(() -> new IllegalStateException(
                        "no concrete " + DroolsInternals.START_OPERATION_METHOD + " on " + sessionType.name()));
        List<Location> locations;
        try {
            locations = startOperation.allLineLocations();
        } catch (AbsentInformationException e) {
            throw new IllegalStateException(DroolsInternals.START_OPERATION_METHOD
                    + " carries no line information - the engine jar was built without debug info", e);
        }
        return locations.get(locations.size() - 1);
    }

    private static void sleepUninterruptibly(Duration duration) {
        try {
            Thread.sleep(duration);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static long invokeGetFactCount(ObjectReference sessionInstance, ThreadReference thread) {
        return ((LongValue) JdiInvoke.invokeNoArg(sessionInstance, thread, "getFactCount")).value();
    }

    /**
     * {@code WriteAtParkSpikeIT.insertOnePersonAndFire}'s own rig, verbatim in shape - construct
     * a {@code fixture.Person} remotely, write its fields structurally, then invoke {@code
     * session.insert}/{@code session.fireAllRules} - on the thread this test's own breakpoint
     * caught mid-bracket, not the one a quiescent park would have handed it.
     */
    private static long insertOnePersonAndFire(VirtualMachine vm, ThreadReference thread, ObjectReference session) {
        ReferenceType personType = vm.classesByName(PERSON_CLASS).get(0);
        ClassType personClass = (ClassType) personType;
        Method constructor = JdiInvoke.soleMethod(personType, "<init>", 0);
        ObjectReference person = newInstance(personClass, thread, constructor);

        Field nameField = personType.fieldByName("name");
        Field ageField = personType.fieldByName("age");
        setValue(person, nameField, vm.mirrorOf("t8-spike"));
        setValue(person, ageField, vm.mirrorOf(99));

        JdiInvoke.invoke(session, thread, "insert", 1, List.of(person));
        Value factCount = JdiInvoke.invokeNoArg(session, thread, "getFactCount");
        JdiInvoke.invokeNoArg(session, thread, "fireAllRules");
        return ((LongValue) factCount).value();
    }

    private static ObjectReference newInstance(ClassType type, ThreadReference thread, Method constructor) {
        try {
            return type.newInstance(thread, constructor, List.of(), ObjectReference.INVOKE_SINGLE_THREADED);
        } catch (Exception e) {
            throw new IllegalStateException("could not construct a new " + type.name(), e);
        }
    }

    private static void setValue(ObjectReference target, Field field, Value value) {
        try {
            target.setValue(field, value);
        } catch (Exception e) {
            throw new IllegalStateException("could not set " + field.name(), e);
        }
    }
}
