package dev.kierat.drlshell.jdi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

import com.sun.jdi.Field;
import com.sun.jdi.ObjectReference;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import dev.kierat.drlshell.jdi.fixture.FixtureServiceHandle;
import dev.kierat.drlshell.spi.EngineIdleException;

/**
 * {@code M21} / {@code d-quiescent} / {@code T-3}: a frozen read only ever runs at a genuinely
 * quiescent instant ({@code opCounter == 0}), and the retry that waits for one is bounded - an
 * unbounded retry would be the exact hang this milestone exists to avoid.
 *
 * <p><b>How a target is held permanently "mid-operation" without a second fixture feature.</b>
 * The fixture is first driven fully idle ({@code tickWhenQuiescent=false}, past its own
 * {@code activeForMillis}) so nothing ever touches {@code opCounter} again on its own - then this
 * test sets the counter's own boxed {@code value} field to {@code 1} directly, via one {@link
 * JdiAttachment#frozen} call of its own. Nothing else in the target ever decrements it back to
 * {@code 0} again, which is what makes the retry's own exhaustion deterministic rather than racy.
 */
@Timeout(value = 30, unit = TimeUnit.SECONDS)
class FrozenQuiescenceIT {

    @Test
    void aTargetStuckMidOperationExhaustsTheBoundRatherThanHanging() throws Exception {
        int windowSize = 5;
        long activeForMillis = windowSize * 2L + 500;
        try (FixtureServiceHandle handle = FixtureServiceHandle.start(2, windowSize, activeForMillis)) {
            AttachOutcome outcome = JdiAttachment.attach("127.0.0.1", handle.port(), Duration.ofSeconds(5));
            assertThat(outcome).isInstanceOf(AttachOutcome.Attached.class);
            JdiAttachment attachment = ((AttachOutcome.Attached) outcome).attachment();

            try {
                sleepUninterruptibly(Duration.ofMillis(activeForMillis + 1500));

                attachment.frozen(() -> {
                    setOpCounterTo(attachment, 1);
                    return null;
                });

                assertTimeoutPreemptively(Duration.ofSeconds(5), () ->
                        assertThatThrownBy(() -> attachment.frozenAtQuiescence(Duration.ofMillis(300), () -> "unreachable"))
                                .isInstanceOf(EngineIdleException.class));
            } finally {
                attachment.close();
            }
        }
    }

    private static void setOpCounterTo(JdiAttachment attachment, int value) {
        try {
            Field opCounterField = attachment.sessionType().fieldByName(DroolsInternals.OP_COUNTER_FIELD);
            ObjectReference atomicInteger = (ObjectReference) attachment.sessionInstance().getValue(opCounterField);
            Field valueField = atomicInteger.referenceType().fieldByName("value");
            atomicInteger.setValue(valueField, attachment.virtualMachine().mirrorOf(value));
        } catch (com.sun.jdi.InvalidTypeException | com.sun.jdi.ClassNotLoadedException e) {
            throw new IllegalStateException("could not force opCounter to " + value, e);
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
