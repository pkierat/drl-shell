package dev.kierat.drlshell.jdi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.EnumSet;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import dev.kierat.drlshell.jdi.fixture.FixtureServiceHandle;
import dev.kierat.drlshell.spi.Engine;
import dev.kierat.drlshell.spi.EngineIdleException;
import dev.kierat.drlshell.spi.Primitive;
import dev.kierat.drlshell.spi.WaitDeadline;

/**
 * {@code M24 T-3}: "{@code JdiEngine}'s reads keep {@code FALLBACK_PARK_TIMEOUT} when no deadline
 * is set; an explicit {@code --wait} overrides it, including for the writes that today have no
 * fallback at all." Proved against a real fixture, not merely the CLI-level unit tests that stop
 * at {@code WaitDeadline.current()} - {@link
 * dev.kierat.drlshell.WaitAcceptedByEveryEngineReadingCommandTest} proves a command
 * sets the ambient value; this proves {@link JdiEngine} actually parks by it.
 *
 * <p>{@link Engine#pendingActivations()} has no frozen fallback at all ({@code d-nowrites}), so
 * it always parks for exactly the bound it is given - the cleanest primitive to measure an
 * override against, since nothing else on the path could explain a faster-or-slower failure.
 */
@Timeout(value = 60, unit = TimeUnit.SECONDS)
class WaitDeadlineOverrideIT {

    private static final int WINDOW_SIZE = 5;
    private static final long ACTIVE_FOR_MILLIS = WINDOW_SIZE * 2L + 500;
    private static final Duration OVERRIDE = Duration.ofMillis(300);

    @Test
    void anExplicitDeadlineOverridesPendingActivationsDefaultParkBound() throws Exception {
        try (FixtureServiceHandle handle = FixtureServiceHandle.start(2, WINDOW_SIZE, ACTIVE_FOR_MILLIS)) {
            AttachOutcome outcome = JdiAttachment.attach("127.0.0.1", handle.port(), Duration.ofSeconds(10));
            assertThat(outcome).isInstanceOf(AttachOutcome.Attached.class);
            JdiAttachment attachment = ((AttachOutcome.Attached) outcome).attachment();
            try {
                sleepUninterruptibly(Duration.ofMillis(ACTIVE_FOR_MILLIS + 1500));
                JdiEngine engine = new JdiEngine(attachment, EnumSet.allOf(Primitive.class), Capability.Mode.READ_ONLY);

                long startNanos = System.nanoTime();
                WaitDeadline.set(OVERRIDE);
                try {
                    assertThatThrownBy(engine::pendingActivations).isInstanceOf(EngineIdleException.class);
                } finally {
                    WaitDeadline.clear();
                }
                Duration elapsed = Duration.ofNanos(System.nanoTime() - startNanos);

                // Comfortably under JdiAttachment.DEFAULT_PARK_TIMEOUT (2000 ms, this primitive's
                // own un-overridden fallback) and comfortably over OVERRIDE's own 300 ms floor -
                // proof the override, not the default, governed this wait.
                assertThat(elapsed)
                        .as("a 300 ms override must be honoured, not the primitive's own 2000 ms default")
                        .isGreaterThanOrEqualTo(OVERRIDE)
                        .isLessThan(Duration.ofMillis(1500));
            } finally {
                attachment.close();
            }
            handle.stopAndAwaitReport();
            assertThat(handle.violations()).isZero();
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
