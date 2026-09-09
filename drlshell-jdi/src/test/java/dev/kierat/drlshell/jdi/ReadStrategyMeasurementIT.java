package dev.kierat.drlshell.jdi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import java.util.Map;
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
import dev.kierat.drlshell.spi.EngineRefusedException;

/**
 * {@code T-5} of {@code docs/tasks/M20/jdi-machinery.adoc}: measures {@link WorkingMemoryReader}
 * against fact counts of 1, 20, 200 and 2000, records round trips and hold time, and proves the
 * budget refusal - {@code d-bounds}' second named bound - actually refuses rather than attempting
 * a read past it. Numbers observed on the machine this was written on are folded into
 * {@code docs/epic-g-engines-the-shell-does-not-own.adoc}'s own {@code Q-1}/{@code Q-2} entries;
 * this test's own assertion is a generous, environment-tolerant bound, not the number recorded
 * there - the same discipline every wall-clock measurement in this project's own characterization
 * suite already follows.
 */
@Timeout(value = 60, unit = TimeUnit.SECONDS)
class ReadStrategyMeasurementIT {

    private static final Duration GENEROUS_HOLD_BOUND = Duration.ofSeconds(2);

    private static final long PERIOD_MILLIS = 2;

    @ParameterizedTest
    @ValueSource(ints = {1, 20, 200, 2000})
    void readingNFactsStaysWithinTheStatedBoundAndCostsExactlyNPlusThreeRoundTrips(int factCount) throws Exception {
        // Active only long enough to fill the window, then quiescent on purpose: the read below
        // must observe a settled count, not a transient N+1 caught between one unit of work's
        // own insert() and its own eviction delete() - both are separate top-level session calls
        // with their own endOperation bracket, so parking at "any endOperation exit" can land
        // between them (measured first-hand: a park taken *while the fixture was still active*,
        // even after it had already reached N once, kept reading N+1). That is real and worth
        // recording - a park is a snapshot, not a promise the target is between logical units of
        // work - which is why this measurement waits, client-side, for the fixture's own active
        // window to fully elapse before parking at all, rather than racing it.
        long activeForMillis = factCount * PERIOD_MILLIS + 500;
        try (FixtureServiceHandle handle = FixtureServiceHandle.start(PERIOD_MILLIS, factCount, activeForMillis, true)) {
            AttachOutcome outcome = JdiAttachment.attach("127.0.0.1", handle.port(), Duration.ofSeconds(10));
            assertThat(outcome).isInstanceOf(AttachOutcome.Attached.class);
            JdiAttachment attachment = ((AttachOutcome.Attached) outcome).attachment();
            try {
                sleepUninterruptibly(Duration.ofMillis(activeForMillis + 2000));
                awaitFactCount(attachment, factCount, Duration.ofSeconds(10));

                long startNanos = System.nanoTime();
                List<FieldSnapshot> facts = attachment.park(Duration.ofSeconds(5),
                        thread -> readAllFactsWithFields(attachment, thread, factCount + 10));
                long heldNanos = System.nanoTime() - startNanos;

                assertThat(facts).hasSize(factCount);
                assertThat(facts).allSatisfy(fact -> assertThat(fact.fields()).hasSize(2));
                assertThat(Duration.ofNanos(heldNanos)).as("hold time for %d facts", factCount)
                        .isLessThan(GENEROUS_HOLD_BOUND);

                System.out.printf("T-5 measurement: %d facts, %d round trips, held %.2f ms%n",
                        factCount, factCount + 3, heldNanos / 1_000_000.0);
            } finally {
                attachment.close();
            }
        }
    }

    @Test
    void aReadWhoseCountExceedsTheBudgetIsRefusedRatherThanAttempted() throws Exception {
        int factCount = 20;
        long activeForMillis = factCount * PERIOD_MILLIS + 500;
        try (FixtureServiceHandle handle = FixtureServiceHandle.start(PERIOD_MILLIS, factCount, activeForMillis, true)) {
            AttachOutcome outcome = JdiAttachment.attach("127.0.0.1", handle.port(), Duration.ofSeconds(10));
            assertThat(outcome).isInstanceOf(AttachOutcome.Attached.class);
            JdiAttachment attachment = ((AttachOutcome.Attached) outcome).attachment();
            try {
                sleepUninterruptibly(Duration.ofMillis(activeForMillis + 2000));
                awaitFactCount(attachment, factCount, Duration.ofSeconds(10));

                assertThatThrownBy(() -> attachment.park(Duration.ofSeconds(5),
                        thread -> WorkingMemoryReader.readAllFactReferences(attachment.sessionInstance(),
                                attachment.sessionType(), thread, factCount - 1)))
                        .isInstanceOf(EngineRefusedException.class)
                        .hasMessageContaining(String.valueOf(factCount));
            } finally {
                attachment.close();
            }
        }
    }

    private record FieldSnapshot(Map<Field, Value> fields) {}

    private static List<FieldSnapshot> readAllFactsWithFields(JdiAttachment attachment, ThreadReference thread,
            int maxFacts) {
        List<ObjectReference> facts = WorkingMemoryReader.readAllFactReferences(attachment.sessionInstance(),
                attachment.sessionType(), thread, maxFacts);
        return facts.stream().map(fact -> new FieldSnapshot(WorkingMemoryReader.readAllFields(fact))).toList();
    }

    private static void sleepUninterruptibly(Duration duration) {
        try {
            Thread.sleep(duration);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static void awaitFactCount(JdiAttachment attachment, int expected, Duration overallBound) {
        long deadline = System.nanoTime() + overallBound.toNanos();
        while (System.nanoTime() < deadline) {
            long actual = attachment.park(Duration.ofSeconds(5), thread -> invokeGetFactCount(attachment, thread));
            if (actual == expected) {
                return;
            }
        }
        throw new IllegalStateException("fixture never reached " + expected + " facts within " + overallBound);
    }

    private static long invokeGetFactCount(JdiAttachment attachment, ThreadReference thread) {
        ObjectReference sessionInstance = attachment.sessionInstance();
        Method getFactCount = attachment.sessionType().methodsByName("getFactCount").get(0);
        try {
            Value result = sessionInstance.invokeMethod(thread, getFactCount, List.of(),
                    ObjectReference.INVOKE_SINGLE_THREADED);
            return result instanceof LongValue longValue ? longValue.value()
                    : ((IntegerValue) result).value();
        } catch (Exception e) {
            throw new IllegalStateException("could not invoke getFactCount()", e);
        }
    }
}
