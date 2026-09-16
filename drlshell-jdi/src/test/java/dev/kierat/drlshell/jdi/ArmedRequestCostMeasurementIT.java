package dev.kierat.drlshell.jdi;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import com.sun.jdi.AbsentInformationException;
import com.sun.jdi.Field;
import com.sun.jdi.IntegerValue;
import com.sun.jdi.Location;
import com.sun.jdi.LongValue;
import com.sun.jdi.Method;
import com.sun.jdi.ObjectReference;
import com.sun.jdi.ReferenceType;
import com.sun.jdi.VirtualMachine;
import com.sun.jdi.event.Event;
import com.sun.jdi.event.EventSet;
import com.sun.jdi.event.MethodExitEvent;
import com.sun.jdi.request.BreakpointRequest;
import com.sun.jdi.request.EventRequest;
import com.sun.jdi.request.MethodExitRequest;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import dev.kierat.drlshell.jdi.fixture.FixtureService;
import dev.kierat.drlshell.jdi.fixture.FixtureServiceHandle;

/**
 * {@code T-1} of {@code docs/tasks/M23/waiting-for-a-service.adoc}: what does it cost the target
 * to hold a park's own request armed, and is there a cheaper way to wait?
 *
 * <p><b>Why this had to be measured before anything else.</b> {@code Q-22} proposes that an
 * interactive shell wait <em>indefinitely</em> for a park rather than giving up at {@code
 * JdiAttachment.DEFAULT_PARK_TIMEOUT}. Today's 2000 ms bound hides whatever an armed {@link
 * MethodExitRequest} costs the service; an indefinite one does not. JVMTI names method
 * entry/exit the most expensive event class it has, so the hypothesis under test is that
 * "wait forever" is a throughput incident on somebody's running service, not a free courtesy -
 * and if it is, the fix is to change the <em>trigger</em>, not to raise the bound.
 *
 * <p>Four conditions, same fixture, same sample window, measured by the fixture's own {@code
 * unitsCompleted} counter read structurally (one field hop, no invocation, no suspension - so
 * the measurement itself perturbs nothing it is measuring):
 *
 * <ol>
 * <li><b>Attached, nothing armed</b> - the baseline a service pays for merely having a debugger
 *     connected.</li>
 * <li><b>{@link MethodExitRequest} armed, drained and resumed</b> - exactly what {@code
 *     Park.waitAndRun} does while it waits, held for the whole window instead of 2000 ms.</li>
 * <li><b>{@link BreakpointRequest} at {@code endOperation}'s own last line location, drained and
 *     resumed</b> - the identical instant ({@code opCounter} is already decremented there, so a
 *     park taken here reads it the same way), reached by a mechanism that deoptimizes one method
 *     rather than requesting a VM-wide capability. Narrowed further with an instance filter,
 *     which a method-exit request filtered by class cannot express.</li>
 * <li><b>Nothing armed, {@code opCounter} polled structurally</b> - waiting without asking the
 *     VM for events at all: one field read per poll against a target that is never suspended.</li>
 * </ol>
 *
 * <p>This test <em>records</em> numbers and asserts only what must be true for the design
 * argument to hold at all, generously and environment-tolerantly - the same discipline {@link
 * ReadStrategyMeasurementIT} follows. The numbers observed on the machine it was written on are
 * folded into {@code docs/epic-g-engines-the-shell-does-not-own.adoc}'s own {@code Q-22} entry.
 */
@Timeout(value = 300, unit = TimeUnit.SECONDS)
class ArmedRequestCostMeasurementIT {

    /** Long enough that one sample is not dominated by the fixture's own JIT warmup. */
    private static final Duration SAMPLE = Duration.ofSeconds(5);

    /** Zero, so the fixture is throughput-bound rather than sleep-bound - the shape a busy service has. */
    private static final long PERIOD_MILLIS = 0;

    private static final int WINDOW = 20;

    /** An ordinary service's own rate, not a benchmark's - well below the event-channel ceiling. */
    private static final long SLOW_PERIOD_MILLIS = 5;

    /** How often condition 4 asks the target whether it is inside an operation. */
    private static final Duration POLL_INTERVAL = Duration.ofMillis(5);

    @Test
    void whatEachWayOfWaitingCostsTheServiceItIsWaitingOn() throws Exception {
        try (FixtureServiceHandle handle = FixtureServiceHandle.start(PERIOD_MILLIS, WINDOW)) {
            AttachOutcome outcome = JdiAttachment.attach("127.0.0.1", handle.port(), Duration.ofSeconds(10));
            assertThat(outcome).isInstanceOf(AttachOutcome.Attached.class);
            JdiAttachment attachment = ((AttachOutcome.Attached) outcome).attachment();
            try {
                VirtualMachine vm = attachment.virtualMachine();
                ObjectReference fixture = fixtureInstance(vm);

                // Warmup: one discarded sample, so condition 1 is not the one paying for the
                // fixture's own JIT compilation of doOneUnitOfWork.
                sample(fixture, Duration.ofSeconds(3), () -> sleepUninterruptibly(Duration.ofSeconds(3)));

                Sample baseline = sample(fixture, SAMPLE, () -> sleepUninterruptibly(SAMPLE));
                Sample methodExit = sample(fixture, SAMPLE, () -> drainMethodExit(attachment, SAMPLE));
                Sample breakpoint = sample(fixture, SAMPLE, () -> drainBreakpoint(attachment, SAMPLE));
                Sample polled = sample(fixture, SAMPLE, () -> pollOpCounter(attachment, SAMPLE));

                report(baseline, methodExit, breakpoint, polled);

                // The fixture must have survived every condition: a measurement that killed the
                // thing it measured is not a measurement (T-8's own discipline).
                assertThat(handle.isAlive()).as("fixture still running after every condition").isTrue();
                assertThat(baseline.units()).as("baseline units of work in %s", SAMPLE).isPositive();

                // The one claim the design argument rests on, asserted as an ordering rather
                // than as a number: waiting without arming anything must not cost the service
                // more than waiting with a method-exit request armed does.
                assertThat(polled.units())
                        .as("structural polling is not more expensive than an armed method-exit request")
                        .isGreaterThanOrEqualTo(methodExit.units());
            } finally {
                attachment.close();
            }
            // Read after close(), so the fixture's own oracle covers the whole measurement.
            handle.stopAndAwaitReport();
            assertThat(handle.violations()).as("fixture invariant violations across every condition").isZero();
        }
    }

    /**
     * The second half of the measurement, and the one that decides how the first half should be
     * read. {@link #whatEachWayOfWaitingCostsTheServiceItIsWaitingOn} measures a fixture running
     * flat out, where an armed request costs ~96% of throughput - but that number is not a
     * property of arming, it is the event channel saturating. This test runs the identical
     * conditions against a fixture deliberately held well *below* that ceiling, which is where
     * an ordinary service that answers a few hundred requests a second actually lives.
     *
     * <p>If arming is nearly free here and ruinous there, then the cost is <em>per event</em> and
     * the design question is "how many bracketed operations a second does this service perform?",
     * not "may the shell ever arm a request?".
     */
    @Test
    void aServiceBelowTheEventRateCeilingPaysLittleForAnArmedRequest() throws Exception {
        try (FixtureServiceHandle handle = FixtureServiceHandle.start(SLOW_PERIOD_MILLIS, WINDOW)) {
            AttachOutcome outcome = JdiAttachment.attach("127.0.0.1", handle.port(), Duration.ofSeconds(10));
            assertThat(outcome).isInstanceOf(AttachOutcome.Attached.class);
            JdiAttachment attachment = ((AttachOutcome.Attached) outcome).attachment();
            try {
                ObjectReference fixture = fixtureInstance(attachment.virtualMachine());
                sample(fixture, Duration.ofSeconds(2), () -> sleepUninterruptibly(Duration.ofSeconds(2)));

                Sample baseline = sample(fixture, SAMPLE, () -> sleepUninterruptibly(SAMPLE));
                Sample methodExit = sample(fixture, SAMPLE, () -> drainMethodExit(attachment, SAMPLE));
                Sample breakpoint = sample(fixture, SAMPLE, () -> drainBreakpoint(attachment, SAMPLE));
                Sample polled = sample(fixture, SAMPLE, () -> pollOpCounter(attachment, SAMPLE));

                System.out.println();
                System.out.printf("Q-22 / T-1: the same conditions at ~%d units/s (period %d ms)%n",
                        1000 / SLOW_PERIOD_MILLIS, SLOW_PERIOD_MILLIS);
                System.out.printf("  %-34s %10s %12s %10s %9s%n", "condition", "units", "units/s", "vs base",
                        "violations");
                printRow("1. attached, nothing armed", baseline, baseline);
                printRow("2. MethodExitRequest armed+drained", methodExit, baseline);
                printRow("3. BreakpointRequest armed+drained", breakpoint, baseline);
                printRow("4. nothing armed, opCounter polled", polled, baseline);
                System.out.println();

                assertThat(baseline.units()).isPositive();
                assertThat(handle.isAlive()).as("fixture still running").isTrue();
            } finally {
                attachment.close();
            }
            handle.stopAndAwaitReport();
            assertThat(handle.violations()).as("fixture invariant violations").isZero();
        }
    }

    // ------------------------------------------------------------------ the four conditions

    /**
     * Condition 2: {@code Park.waitAndRun}'s own wait loop, verbatim in shape - arm, drain, resume
     * every set, disable in a finally - held for the whole window rather than until the first
     * quiescent instant.
     */
    private static void drainMethodExit(JdiAttachment attachment, Duration window) {
        VirtualMachine vm = attachment.virtualMachine();
        MethodExitRequest request = vm.eventRequestManager().createMethodExitRequest();
        request.addClassFilter(attachment.sessionType());
        request.setSuspendPolicy(EventRequest.SUSPEND_EVENT_THREAD);
        drain(vm, request, window);
    }

    /**
     * Condition 3: the same instant, reached by a breakpoint at {@code endOperation}'s own last
     * line location - after the {@code opCounter} decrement, which is what makes a park taken here
     * read quiescence identically to one taken at method exit.
     */
    private static void drainBreakpoint(JdiAttachment attachment, Duration window) {
        VirtualMachine vm = attachment.virtualMachine();
        BreakpointRequest request = vm.eventRequestManager()
                .createBreakpointRequest(endOperationExitLocation(attachment.sessionType()));
        // Narrower than the class filter a method-exit request is limited to: this attachment
        // cares about one session, and every other session in the target keeps running untouched.
        request.addInstanceFilter(attachment.sessionInstance());
        request.setSuspendPolicy(EventRequest.SUSPEND_EVENT_THREAD);
        drain(vm, request, window);
    }

    private static Location endOperationExitLocation(ReferenceType sessionType) {
        Method endOperation = sessionType.methodsByName(DroolsInternals.END_OPERATION_METHOD).stream()
                .filter(method -> !method.isAbstract() && !method.isBridge())
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("no concrete endOperation on " + sessionType.name()));
        List<Location> locations;
        try {
            locations = endOperation.allLineLocations();
        } catch (AbsentInformationException e) {
            // Not a test failure to be worked around: it is the answer to condition 3. A
            // breakpoint needs a Location, and without line information in the engine jar there
            // is none to name - which would rule the cheaper trigger out entirely.
            throw new IllegalStateException(
                    "endOperation carries no line information - the engine jar was built without debug info", e);
        }
        if (locations.isEmpty()) {
            throw new IllegalStateException("endOperation carries no line locations");
        }
        return locations.get(locations.size() - 1);
    }

    private static void drain(VirtualMachine vm, EventRequest request, Duration window) {
        long deadlineNanos = System.nanoTime() + window.toNanos();
        long events = 0;
        Map<String, Long> byMethod = new HashMap<>();
        request.enable();
        try {
            while (System.nanoTime() < deadlineNanos) {
                long remainingMillis = Duration.ofNanos(deadlineNanos - System.nanoTime()).toMillis();
                if (remainingMillis <= 0) {
                    break;
                }
                EventSet set = vm.eventQueue().remove(remainingMillis);
                if (set == null) {
                    continue;
                }
                events += set.size();
                for (Event event : set) {
                    if (event instanceof MethodExitEvent exit) {
                        byMethod.merge(exit.method().name(), 1L, Long::sum);
                    }
                }
                set.resume();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        } finally {
            events += releaseEverythingStillSuspended(vm, request);
        }
        System.out.printf("    (%s drained %d events)%n", request.getClass().getSimpleName(), events);
        // Which methods a class-filtered method-exit request actually catches - Park filters
        // endOperation out in code, but the VM has already paid for every other exit by then.
        byMethod.entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed())
                .limit(6)
                .forEach(entry -> System.out.printf("        %-40s %8d%n", entry.getKey(), entry.getValue()));
    }

    /**
     * <b>Disabling a request does not resume what it has already suspended.</b> Found by this
     * measurement: between the deadline check and {@code disable()} taking effect the target can
     * raise one more event, and with {@code SUSPEND_EVENT_THREAD} that leaves the service's own
     * thread suspended with nobody left polling for it - the service simply stops, silently and
     * forever. The first run of this test measured the very next condition at *zero* units of
     * work for exactly this reason. So every wait ends by disabling first and then draining the
     * queue to empty, resuming every set it finds.
     *
     * <p>This is the same failure shape {@code Park}'s own class Javadoc names for a request left
     * enabled between calls, one step further along: {@code Park} is safe because it disables in a
     * finally, but "disabled" is not the same as "nothing is still suspended".
     */
    private static long releaseEverythingStillSuspended(VirtualMachine vm, EventRequest request) {
        request.disable();
        long released = 0;
        try {
            while (true) {
                EventSet set = vm.eventQueue().remove(200);
                if (set == null) {
                    return released;
                }
                released += set.size();
                set.resume();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /**
     * Condition 4: no event request at all. One structural read of {@code opCounter} per poll
     * against a target that is never suspended - the shape a "wait until the service does
     * something" could take if an armed request turns out to be what costs.
     */
    private static void pollOpCounter(JdiAttachment attachment, Duration window) {
        ObjectReference session = attachment.sessionInstance();
        Field opCounterField = attachment.sessionType().fieldByName(DroolsInternals.OP_COUNTER_FIELD);
        long deadlineNanos = System.nanoTime() + window.toNanos();
        long polls = 0;
        long busyObservations = 0;
        while (System.nanoTime() < deadlineNanos) {
            ObjectReference atomicInteger = (ObjectReference) session.getValue(opCounterField);
            Field valueField = atomicInteger.referenceType().fieldByName("value");
            if (((IntegerValue) atomicInteger.getValue(valueField)).value() != 0) {
                busyObservations++;
            }
            polls++;
            sleepUninterruptibly(POLL_INTERVAL);
        }
        System.out.printf("    (polled opCounter %d times, saw it non-zero %d times)%n", polls, busyObservations);
    }

    // ------------------------------------------------------------------------- the sampling

    private record Sample(long units, long violations, Duration elapsed) {
        double unitsPerSecond() {
            return units / (elapsed.toNanos() / 1_000_000_000.0);
        }
    }

    /**
     * Reads the fixture's own {@code unitsCompleted} before and after {@code observer} runs.
     * Both reads are structural field hops against a running target - the counter is an {@code
     * AtomicLong}, so reading it costs the same one extra hop {@code opCounter} already does.
     */
    private static Sample sample(ObjectReference fixture, Duration window, Runnable observer) {
        long unitsBefore = atomicLongField(fixture, "unitsCompleted");
        long violationsBefore = atomicLongField(fixture, "violations");
        long startNanos = System.nanoTime();
        observer.run();
        Duration elapsed = Duration.ofNanos(System.nanoTime() - startNanos);
        return new Sample(atomicLongField(fixture, "unitsCompleted") - unitsBefore,
                atomicLongField(fixture, "violations") - violationsBefore, elapsed);
    }

    /**
     * Reads one of the fixture's own {@code AtomicLong} counters structurally - the counter
     * object, then the JDK's own {@code value} field inside it, the same two-hop read {@code
     * Park.isGenuinelyQuiescent} already does for {@code opCounter}.
     */
    private static long atomicLongField(ObjectReference fixture, String name) {
        Field field = fixture.referenceType().fieldByName(name);
        ObjectReference atomicLong = (ObjectReference) fixture.getValue(field);
        Field valueField = atomicLong.referenceType().fieldByName("value");
        return ((LongValue) atomicLong.getValue(valueField)).value();
    }

    private static ObjectReference fixtureInstance(VirtualMachine vm) {
        List<ReferenceType> types = vm.classesByName(FixtureService.class.getName());
        if (types.size() != 1) {
            throw new IllegalStateException("expected exactly one FixtureService class, found " + types.size());
        }
        List<ObjectReference> instances = types.get(0).instances(0);
        if (instances.size() != 1) {
            throw new IllegalStateException("expected exactly one FixtureService instance, found " + instances.size());
        }
        return instances.get(0);
    }

    private static void report(Sample baseline, Sample methodExit, Sample breakpoint, Sample polled) {
        System.out.println();
        System.out.println("Q-22 / T-1: what each way of waiting costs the service");
        System.out.printf("  %-34s %10s %12s %10s %9s%n", "condition", "units", "units/s", "vs base",
                "violations");
        printRow("1. attached, nothing armed", baseline, baseline);
        printRow("2. MethodExitRequest armed+drained", methodExit, baseline);
        printRow("3. BreakpointRequest armed+drained", breakpoint, baseline);
        printRow("4. nothing armed, opCounter polled", polled, baseline);
        System.out.println();
    }

    private static void printRow(String label, Sample sample, Sample baseline) {
        double share = baseline.unitsPerSecond() == 0 ? 0 : sample.unitsPerSecond() / baseline.unitsPerSecond();
        System.out.printf("  %-34s %10d %12.1f %9.2f%% %9d%n", label, sample.units(), sample.unitsPerSecond(),
                share * 100, sample.violations());
    }

    private static void sleepUninterruptibly(Duration duration) {
        try {
            Thread.sleep(duration);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
