package dev.kierat.drlshell.jdi;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

import com.sun.jdi.Field;
import com.sun.jdi.IntegerValue;
import com.sun.jdi.LongValue;
import com.sun.jdi.Method;
import com.sun.jdi.ObjectReference;
import com.sun.jdi.ThreadReference;
import com.sun.jdi.Value;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import dev.kierat.drlshell.jdi.fixture.FixtureServiceHandle;

/**
 * {@code M21} / {@code Q-20} / {@code T-8}: reproduces this milestone's own measurement inside
 * the build, the same discipline {@link ReadStrategyMeasurementIT} already follows for the
 * parked path - a generous, environment-tolerant bound, never the recorded number itself, since
 * the number belongs to {@code docs/epic-g-engines-the-shell-does-not-own.adoc}'s own {@code
 * Q-20} and this test only has to prove it is still in the right order of magnitude.
 *
 * <p>The second half is {@code Q-20}'s own safety claim: a frozen read against a target that is
 * genuinely busy, not idle, must still find a consistent instant (the walked count agreeing with
 * the object store's own {@code size} field every time) and must not perturb the fixture's own
 * self-checked invariant - the identical oracle {@code Q-18}'s original safety measurement, and
 * {@code NestedOperationParkIT}, both already use.
 */
@Timeout(value = 90, unit = TimeUnit.SECONDS)
class FrozenReadMeasurementIT {

    private static final Duration GENEROUS_HOLD_BOUND = Duration.ofSeconds(2);
    private static final long PERIOD_MILLIS = 2;

    @ParameterizedTest
    @ValueSource(ints = {1, 20, 200, 2000})
    void aFrozenReadOfNFactsStaysWithinTheGenerousBound(int factCount) throws Exception {
        // tickWhenQuiescent=true, exactly ReadStrategyMeasurementIT's own setup: the fixture keeps
        // offering ordinary parks forever, which is what lets awaitFactCount below wait out
        // buildAll()/newKieSession()'s own warmup deterministically rather than against a flat
        // sleep - a margin ReadStrategyMeasurementIT's own class comment already found too tight
        // once, at exactly this fact count. Nothing about the frozen read itself needs the target
        // to have gone genuinely silent; that half is T-5's and T-7's own proof, not this one's.
        long activeForMillis = factCount * PERIOD_MILLIS + 500;
        try (FixtureServiceHandle handle = FixtureServiceHandle.start(PERIOD_MILLIS, factCount, activeForMillis,
                true)) {
            AttachOutcome outcome = JdiAttachment.attach("127.0.0.1", handle.port(), Duration.ofSeconds(10));
            assertThat(outcome).isInstanceOf(AttachOutcome.Attached.class);
            JdiAttachment attachment = ((AttachOutcome.Attached) outcome).attachment();
            try {
                sleepUninterruptibly(Duration.ofMillis(activeForMillis + 2000));
                awaitFactCount(attachment, factCount, Duration.ofSeconds(10));

                long startNanos = System.nanoTime();
                List<ObjectReference> facts = attachment.frozenAtQuiescence(Duration.ofSeconds(5),
                        () -> WorkingMemoryReader.readAllFactReferencesFrozen(attachment.sessionInstance(),
                                factCount + 10));
                long heldNanos = System.nanoTime() - startNanos;

                assertThat(facts).hasSize(factCount);
                assertThat(Duration.ofNanos(heldNanos)).as("frozen hold time for %d facts", factCount)
                        .isLessThan(GENEROUS_HOLD_BOUND);

                System.out.printf("T-8 measurement: %d facts, frozen read held %.2f ms%n",
                        factCount, heldNanos / 1_000_000.0);
            } finally {
                attachment.close();
            }
        }
    }

    @Test
    void twentyFrozenReadsAgainstABusyTargetAgreeWithTheObjectStoreAndPerturbNothing() throws Exception {
        int windowSize = 200;
        long periodMillis = 1;
        try (FixtureServiceHandle handle = FixtureServiceHandle.start(periodMillis, windowSize)) {
            AttachOutcome outcome = JdiAttachment.attach("127.0.0.1", handle.port(), Duration.ofSeconds(10));
            assertThat(outcome).isInstanceOf(AttachOutcome.Attached.class);
            JdiAttachment attachment = ((AttachOutcome.Attached) outcome).attachment();
            try {
                // The window must actually fill before a size/walk comparison is meaningful.
                awaitFactCount(attachment, windowSize, Duration.ofSeconds(10));

                for (int round = 0; round < 20; round++) {
                    SizeAndWalk sizeAndWalk = attachment.frozenAtQuiescence(Duration.ofSeconds(5),
                            () -> readSizeAndWalk(attachment.sessionInstance(), windowSize + 10));
                    assertThat(sizeAndWalk.walked()).as("round %d: walked count vs objectStore.size", round)
                            .isEqualTo(sizeAndWalk.reportedSize());
                    // windowSize, or one past it - never a range chosen to make a flake pass.
                    // The fixture inserts and then trims, and the two are separate session
                    // operations with a quiescent instant between them, so a target caught
                    // between its own insert and its own delete genuinely holds windowSize + 1
                    // facts at that instant. A frozen read seeing that is the freeze working:
                    // this walk reports the target's real state, including the states a target
                    // passes through, and the assertion above - the walk agreeing with the
                    // engine's own counter, exactly - is what pins the walk itself.
                    //
                    // Widened 2026-09-14, when a richer fixture (a Person carrying an object
                    // graph, so a frozen *rendering* has something to render) made the gap wide
                    // enough to be caught. It was always reachable; the old fixture allocated
                    // little enough per unit of work to hide it, which is the kind of pass that
                    // depends on the machine rather than on the code.
                    assertThat(sizeAndWalk.walked()).as("round %d: settled at the window size", round)
                            .isBetween(windowSize, windowSize + 1);
                }
            } finally {
                attachment.close();
            }

            handle.stopAndAwaitReport();
            assertThat(handle.violations()).as("the fixture's own invariant, never perturbed by a freeze").isZero();
        }
    }

    private record SizeAndWalk(int reportedSize, int walked) {}

    private static SizeAndWalk readSizeAndWalk(ObjectReference sessionInstance, int maxFacts) {
        int walked = WorkingMemoryReader.readAllFactReferencesFrozen(sessionInstance, maxFacts).size();
        int reportedSize = readObjectStoreSize(sessionInstance);
        return new SizeAndWalk(reportedSize, walked);
    }

    /**
     * The identical three-hop path {@code WorkingMemoryReader} walks internally, read again here
     * as this test's own independent oracle - not a call into the code it exists to check.
     */
    private static int readObjectStoreSize(ObjectReference sessionInstance) {
        ObjectReference entryPointsManager = (ObjectReference) sessionInstance.getValue(
                sessionInstance.referenceType().fieldByName(DroolsInternals.ENTRY_POINTS_MANAGER_FIELD));
        ObjectReference defaultEntryPoint = (ObjectReference) entryPointsManager.getValue(
                entryPointsManager.referenceType().fieldByName(DroolsInternals.DEFAULT_ENTRY_POINT_FIELD));
        ObjectReference objectStore = (ObjectReference) defaultEntryPoint.getValue(
                defaultEntryPoint.referenceType().fieldByName(DroolsInternals.OBJECT_STORE_FIELD));
        Field sizeField = objectStore.referenceType().fieldByName(DroolsInternals.OBJECT_STORE_SIZE_FIELD);
        return ((IntegerValue) objectStore.getValue(sizeField)).value();
    }

    /**
     * Waits for the fixture's window to fill by reading {@code objectStore.size} structurally -
     * <b>never by parking in a loop</b>, which is what this helper used to do (ported from {@link
     * ReadStrategyMeasurementIT}) and what made it fail under load.
     *
     * <p>{@code ArmedRequestCostMeasurementIT} is what explained it: every park arms a
     * method-exit request, and an armed request costs a service around half its throughput at
     * ordinary rates. So a loop of parks waiting for a busy fixture to reach 200 facts was
     * throttling the very fixture it was waiting for, and on a loaded machine the two raced past
     * the bound. One structural field read costs the target nothing and needs no park at all -
     * {@code Q-20}'s own "two free reads found on the way".
     */
    private static void awaitFactCount(JdiAttachment attachment, int expected, Duration overallBound) {
        long deadline = System.nanoTime() + overallBound.toNanos();
        int last = -1;
        while (System.nanoTime() < deadline) {
            last = readObjectStoreSize(attachment.sessionInstance());
            if (last >= expected) {
                return;
            }
        }
        throw new IllegalStateException("fixture never reached " + expected + " facts within " + overallBound
                + " (last saw " + last + ")");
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
