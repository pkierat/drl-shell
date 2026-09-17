package dev.kierat.drlshell.jdi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.EnumSet;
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
import dev.kierat.drlshell.spi.AwaitResult;
import dev.kierat.drlshell.spi.EngineCancelledException;
import dev.kierat.drlshell.spi.OperationBoundary;
import dev.kierat.drlshell.spi.Primitive;

/**
 * {@code M24 T-5} of {@code docs/tasks/M24/waiting-and-watching.adoc}: proves {@code d-trigger},
 * {@code d-held} and {@code d-budget} against a real target - one breakpoint location, filtered
 * to one requested {@link OperationBoundary.OperationType} by reading its argument, holding
 * rather than resuming on a match, released either explicitly or by the hold-budget watchdog.
 *
 * <p>The fixture inserts, deletes and fires on every tick ({@code FixtureService.doOneUnitOfWork}) -
 * exactly the mix that makes "one location, filtered by argument" worth proving rather than
 * assuming: an unfiltered breakpoint at this location would trigger on the wrong type constantly.
 */
@Timeout(value = 90, unit = TimeUnit.SECONDS)
class AwaitBoundaryIT {

    private static final int WINDOW = 20;
    /** Busy enough that FIRE, INSERT and DELETE are all happening while a test waits. */
    private static final long PERIOD_MILLIS = 5;

    @Test
    void awaitTriggersOnTheRequestedTypeAndHoldsUntilResumed() throws Exception {
        try (FixtureServiceHandle handle = FixtureServiceHandle.start(PERIOD_MILLIS, WINDOW)) {
            AttachOutcome outcome = JdiAttachment.attach("127.0.0.1", handle.port(), Duration.ofSeconds(10));
            assertThat(outcome).isInstanceOf(AttachOutcome.Attached.class);
            JdiAttachment attachment = ((AttachOutcome.Attached) outcome).attachment();
            try {
                JdiEngine engine = new JdiEngine(attachment, EnumSet.allOf(Primitive.class), Capability.Mode.READ_WRITE);
                ObjectReference fixture = fixtureInstance(attachment.virtualMachine());

                AwaitResult result = engine.await(
                        new OperationBoundary(OperationBoundary.OperationType.FIRE, OperationBoundary.Phase.AFTER),
                        Duration.ofSeconds(5));

                assertThat(result).isEqualTo(AwaitResult.TRIGGERED);
                assertThat(attachment.isHolding()).as("the target must be held on a trigger").isTrue();

                // d-held: an ordinary read reuses the hold rather than arming (or timing out) a
                // second park - proved by timing it well under FALLBACK_PARK_TIMEOUT (250 ms),
                // which is what a park-then-frozen fallback would cost if the hold were not reused.
                long startNanos = System.nanoTime();
                List<?> facts = engine.facts(null);
                Duration elapsed = Duration.ofNanos(System.nanoTime() - startNanos);
                assertThat(facts).isNotNull();
                assertThat(elapsed).as("a held read must be near-instant, never falling through to frozen")
                        .isLessThan(Duration.ofMillis(100));

                engine.resume();
                assertThat(attachment.isHolding()).isFalse();

                long before = unitsCompleted(fixture);
                Thread.sleep(500);
                long after = unitsCompleted(fixture);
                assertThat(after - before).as("units of work completed in 500 ms after resume()").isPositive();
            } finally {
                attachment.close();
            }
            handle.stopAndAwaitReport();
            assertThat(handle.violations()).isZero();
        }
    }

    @Test
    void awaitOnlyTriggersOnTheRequestedTypeNotOnAnyOperation() throws Exception {
        try (FixtureServiceHandle handle = FixtureServiceHandle.start(PERIOD_MILLIS, WINDOW)) {
            AttachOutcome outcome = JdiAttachment.attach("127.0.0.1", handle.port(), Duration.ofSeconds(10));
            assertThat(outcome).isInstanceOf(AttachOutcome.Attached.class);
            JdiAttachment attachment = ((AttachOutcome.Attached) outcome).attachment();
            try {
                JdiEngine engine = new JdiEngine(attachment, EnumSet.allOf(Primitive.class), Capability.Mode.READ_WRITE);

                // The fixture never assigns a global after its own one-time setup, so this
                // deadline must elapse untriggered even though FIRE/INSERT/DELETE keep firing the
                // identical breakpoint location throughout the wait.
                AwaitResult result = engine.await(new OperationBoundary(
                        OperationBoundary.OperationType.SET_GLOBAL, OperationBoundary.Phase.AFTER),
                        Duration.ofSeconds(2));

                assertThat(result).isEqualTo(AwaitResult.NOT_TRIGGERED);
                assertThat(attachment.isHolding()).as("nothing left armed after an untriggered wait").isFalse();
            } finally {
                attachment.close();
            }
            handle.stopAndAwaitReport();
            assertThat(handle.violations()).isZero();
        }
    }

    @Test
    void anUnresumedHoldIsReleasedByTheBudgetWatchdog() throws Exception {
        try (FixtureServiceHandle handle = FixtureServiceHandle.start(PERIOD_MILLIS, WINDOW)) {
            AttachOutcome outcome = JdiAttachment.attach("127.0.0.1", handle.port(), Duration.ofSeconds(10));
            assertThat(outcome).isInstanceOf(AttachOutcome.Attached.class);
            JdiAttachment attachment = ((AttachOutcome.Attached) outcome).attachment();
            try {
                JdiEngine engine = new JdiEngine(attachment, EnumSet.allOf(Primitive.class), Capability.Mode.READ_WRITE);
                ObjectReference fixture = fixtureInstance(attachment.virtualMachine());

                AwaitResult result = engine.await(
                        new OperationBoundary(OperationBoundary.OperationType.FIRE, OperationBoundary.Phase.AFTER),
                        Duration.ofSeconds(5));
                assertThat(result).isEqualTo(AwaitResult.TRIGGERED);
                assertThat(attachment.isHolding()).isTrue();

                // Deliberately never calls resume() - the whole point of this test - and waits
                // past d-budget's own 5 s bound.
                Thread.sleep(6000);
                assertThat(attachment.isHolding())
                        .as("the hold-budget watchdog must release an unresumed hold on its own").isFalse();

                long before = unitsCompleted(fixture);
                Thread.sleep(500);
                long after = unitsCompleted(fixture);
                assertThat(after - before).as("units of work completed after the watchdog's own release")
                        .isPositive();
            } finally {
                attachment.close();
            }
            handle.stopAndAwaitReport();
            assertThat(handle.violations()).isZero();
        }
    }

    /**
     * {@code M24 T-8} unblocked {@code Phase.BEFORE} ({@code StartOperationInvocationSpikeIT}'s
     * own measurement cleared it) - this is {@link #awaitTriggersOnTheRequestedTypeAndHoldsUntilResumed}'s
     * own scenario, at the opposite bracket edge: {@code startOperation}'s exit (`opCounter >= 1`,
     * genuinely inside the operation) rather than {@code endOperation}'s.
     */
    @Test
    void beforeTriggersAndHoldsUntilResumed() throws Exception {
        try (FixtureServiceHandle handle = FixtureServiceHandle.start(PERIOD_MILLIS, WINDOW)) {
            AttachOutcome outcome = JdiAttachment.attach("127.0.0.1", handle.port(), Duration.ofSeconds(10));
            assertThat(outcome).isInstanceOf(AttachOutcome.Attached.class);
            JdiAttachment attachment = ((AttachOutcome.Attached) outcome).attachment();
            try {
                JdiEngine engine = new JdiEngine(attachment, EnumSet.allOf(Primitive.class), Capability.Mode.READ_WRITE);

                AwaitResult result = engine.await(new OperationBoundary(
                        OperationBoundary.OperationType.FIRE, OperationBoundary.Phase.BEFORE), Duration.ofSeconds(5));

                assertThat(result).isEqualTo(AwaitResult.TRIGGERED);
                assertThat(attachment.isHolding()).isTrue();

                engine.resume();
                assertThat(attachment.isHolding()).isFalse();
            } finally {
                attachment.close();
            }
            handle.stopAndAwaitReport();
            assertThat(handle.violations()).isZero();
        }
    }

    @Test
    void cancellingAWaitForTheBoundaryReportsCancellationRatherThanTimingOut() throws Exception {
        try (FixtureServiceHandle handle = FixtureServiceHandle.start(PERIOD_MILLIS, WINDOW)) {
            AttachOutcome outcome = JdiAttachment.attach("127.0.0.1", handle.port(), Duration.ofSeconds(10));
            assertThat(outcome).isInstanceOf(AttachOutcome.Attached.class);
            JdiAttachment attachment = ((AttachOutcome.Attached) outcome).attachment();
            try {
                JdiEngine engine = new JdiEngine(attachment, EnumSet.allOf(Primitive.class), Capability.Mode.READ_WRITE);

                Thread canceller = new Thread(() -> {
                    sleepUninterruptibly(Duration.ofMillis(300));
                    attachment.requestCancellation();
                });
                canceller.start();

                long startNanos = System.nanoTime();
                assertThatThrownBy(() -> engine.await(new OperationBoundary(
                        OperationBoundary.OperationType.SET_GLOBAL, OperationBoundary.Phase.AFTER),
                        Duration.ofSeconds(10)))
                        .isInstanceOf(EngineCancelledException.class);
                canceller.join();
                assertThat(Duration.ofNanos(System.nanoTime() - startNanos))
                        .as("a cancelled await returns promptly rather than serving out its own bound")
                        .isLessThan(Duration.ofSeconds(2));
                assertThat(attachment.isHolding()).isFalse();
            } finally {
                attachment.close();
            }
            handle.stopAndAwaitReport();
            assertThat(handle.violations()).isZero();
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
        return types.get(0).instances(0).get(0);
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
