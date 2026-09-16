package dev.kierat.drlshell.jdi;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

import com.sun.jdi.Field;
import com.sun.jdi.LongValue;
import com.sun.jdi.ObjectReference;
import com.sun.jdi.ReferenceType;
import com.sun.jdi.VirtualMachine;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import dev.kierat.drlshell.jdi.fixture.FixtureService;
import dev.kierat.drlshell.jdi.fixture.FixtureServiceHandle;
import dev.kierat.drlshell.spi.EngineIdleException;

/**
 * {@code T-2} of {@code docs/tasks/M23/waiting-for-a-service.adoc}: <b>a park that times out must
 * leave nothing suspended.</b>
 *
 * <p>Found by {@link ArmedRequestCostMeasurementIT}, not reasoned: its first run measured the
 * condition immediately after an armed wait at <em>zero</em> units of work, because the fixture's
 * only thread had been left suspended by an event nobody resumed.
 *
 * <p>{@link Park#run} disables its request in a {@code finally}, which is what its own class
 * Javadoc promises - but <b>"disabled" is not "nothing is still suspended"</b>. Between the wait
 * loop's last {@code EventQueue.remove} returning and {@code disable()} taking effect, the target
 * can raise one more {@code endOperation} exit. With {@code SUSPEND_EVENT_THREAD} that event
 * suspends the service's own thread and lands in a queue this park is about to stop reading, so
 * the suspension is never released. The service stops - silently, permanently, with no
 * diagnostic on either side. It is the same failure shape the Javadoc already names for a request
 * left enabled between calls, one step further along, and the timeout path is where it bites,
 * since that is the only path that stops reading the queue while the request is still armed.
 *
 * <p>A busy target is the one that reproduces it: at ~47 filtered events per unit of work
 * ({@code T-1}), the window between the last read and the disable is rarely empty.
 */
@Timeout(value = 180, unit = TimeUnit.SECONDS)
class ParkTimeoutSuspensionIT {

    /** Tight enough that the fixture is producing events continuously while the park gives up. */
    private static final long PERIOD_MILLIS = 0;

    private static final int WINDOW = 20;

    /** Short enough to time out against a busy target, so every attempt takes the timeout path. */
    private static final Duration DOOMED_BOUND = Duration.ofMillis(1);

    private static final int ATTEMPTS = 60;

    @Test
    void aParkThatTimesOutLeavesTheServiceRunning() throws Exception {
        try (FixtureServiceHandle handle = FixtureServiceHandle.start(PERIOD_MILLIS, WINDOW)) {
            AttachOutcome outcome = JdiAttachment.attach("127.0.0.1", handle.port(), Duration.ofSeconds(10));
            assertThat(outcome).isInstanceOf(AttachOutcome.Attached.class);
            JdiAttachment attachment = ((AttachOutcome.Attached) outcome).attachment();
            try {
                ObjectReference fixture = fixtureInstance(attachment.virtualMachine());

                int timedOut = 0;
                for (int attempt = 0; attempt < ATTEMPTS; attempt++) {
                    try {
                        attachment.park(DOOMED_BOUND, thread -> thread);
                    } catch (EngineIdleException expected) {
                        timedOut++;
                    }
                }
                assertThat(timedOut).as("attempts that actually took the timeout path").isPositive();

                // The whole assertion: the service is still doing work. Sampled after every park
                // has returned, so nothing this test holds can be what keeps the target moving.
                long before = unitsCompleted(fixture);
                Thread.sleep(1000);
                long after = unitsCompleted(fixture);

                assertThat(after - before)
                        .as("units of work completed in 1 s after %d timed-out parks", timedOut)
                        .isPositive();
            } finally {
                attachment.close();
            }
        }
    }

    private static long unitsCompleted(ObjectReference fixture) {
        Field field = fixture.referenceType().fieldByName("unitsCompleted");
        ObjectReference atomicLong = (ObjectReference) fixture.getValue(field);
        Field valueField = atomicLong.referenceType().fieldByName("value");
        return ((LongValue) atomicLong.getValue(valueField)).value();
    }

    private static ObjectReference fixtureInstance(VirtualMachine vm) {
        List<ReferenceType> types = vm.classesByName(FixtureService.class.getName());
        List<ObjectReference> instances = types.get(0).instances(0);
        return instances.get(0);
    }
}
