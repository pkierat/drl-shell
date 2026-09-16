package dev.kierat.drlshell.jdi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import com.sun.jdi.Field;
import com.sun.jdi.ObjectReference;
import com.sun.jdi.Value;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import dev.kierat.drlshell.jdi.fixture.FixtureServiceHandle;
import dev.kierat.drlshell.spi.EngineRefusedException;

/**
 * {@code M21} / {@code T-4}: the structural working-memory read - {@code Q-20}'s own measured
 * path - against a fixture that has gone genuinely idle, so no park could ever answer this
 * question at all. Reuses {@link WorkingMemoryReader#readAllFields} unchanged; this class only
 * ever adds the reference-gathering half.
 */
@Timeout(value = 30, unit = TimeUnit.SECONDS)
class FrozenWorkingMemoryReadIT {

    @ParameterizedTest
    @ValueSource(ints = {1, 20, 200})
    void theFrozenWalkFindsExactlyWhatTheFixtureInserted(int factCount) throws Exception {
        long periodMillis = 2;
        long activeForMillis = factCount * periodMillis + 500;
        try (FixtureServiceHandle handle = FixtureServiceHandle.start(periodMillis, factCount, activeForMillis)) {
            AttachOutcome outcome = JdiAttachment.attach("127.0.0.1", handle.port(), Duration.ofSeconds(10));
            assertThat(outcome).isInstanceOf(AttachOutcome.Attached.class);
            JdiAttachment attachment = ((AttachOutcome.Attached) outcome).attachment();
            try {
                sleepUninterruptibly(Duration.ofMillis(activeForMillis + 1500));

                List<ObjectReference> facts = attachment.frozenAtQuiescence(Duration.ofSeconds(2),
                        () -> WorkingMemoryReader.readAllFactReferencesFrozen(attachment.sessionInstance(),
                                factCount + 10));

                assertThat(facts).hasSize(factCount);
                for (ObjectReference fact : facts) {
                    Map<Field, Value> fields = WorkingMemoryReader.readAllFields(fact);
                    assertThat(fields).hasSize(5);
                }
            } finally {
                attachment.close();
            }
        }
    }

    @Test
    void aFrozenListingPastTheBudgetIsRefused() throws Exception {
        int factCount = 20;
        long activeForMillis = factCount * 2L + 500;
        try (FixtureServiceHandle handle = FixtureServiceHandle.start(2, factCount, activeForMillis)) {
            AttachOutcome outcome = JdiAttachment.attach("127.0.0.1", handle.port(), Duration.ofSeconds(10));
            assertThat(outcome).isInstanceOf(AttachOutcome.Attached.class);
            JdiAttachment attachment = ((AttachOutcome.Attached) outcome).attachment();
            try {
                sleepUninterruptibly(Duration.ofMillis(activeForMillis + 1500));

                assertThatThrownBy(() -> attachment.frozenAtQuiescence(Duration.ofSeconds(2),
                        () -> WorkingMemoryReader.readAllFactReferencesFrozen(attachment.sessionInstance(),
                                factCount - 1)))
                        .isInstanceOf(EngineRefusedException.class)
                        .hasMessageContaining(String.valueOf(factCount));
            } finally {
                attachment.close();
            }
        }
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
