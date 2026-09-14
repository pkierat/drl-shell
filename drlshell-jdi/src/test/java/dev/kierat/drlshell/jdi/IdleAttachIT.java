package dev.kierat.drlshell.jdi;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import dev.kierat.drlshell.jdi.fixture.FixtureServiceHandle;

/**
 * {@code M21} / {@code d-preflight} / {@code T-5}: {@code attach} stops parking - a service
 * already idle before this shell ever connects to it must still be attachable, with a narrower
 * capability set, rather than refused outright. Before this task, the preflight's own park at
 * {@code isThreadSafe()} timed out against exactly this fixture, and the refusal named it
 * ("never quiesced during preflight") - that refusal is the failure this test was first seen
 * against.
 */
@Timeout(value = 30, unit = TimeUnit.SECONDS)
class IdleAttachIT {

    @Test
    void attachingToAnAlreadyIdleServiceSucceeds() throws Exception {
        int windowSize = 5;
        long activeForMillis = windowSize * 2L + 500;
        try (FixtureServiceHandle handle = FixtureServiceHandle.start(2, windowSize, activeForMillis)) {
            sleepUninterruptibly(Duration.ofMillis(activeForMillis + 1500));

            AttachOutcome outcome = JdiAttachment.attach("127.0.0.1", handle.port(), Duration.ofSeconds(5));

            assertThat(outcome).isInstanceOfSatisfying(AttachOutcome.Attached.class,
                    attached -> attached.attachment().close());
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
