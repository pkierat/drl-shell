package dev.kierat.drlshell.jdi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;

import dev.kierat.drlshell.jdi.fixture.FixtureServiceExtension;
import dev.kierat.drlshell.jdi.fixture.FixtureServiceHandle;

/**
 * {@code M21} / {@code d-freeze} / {@code T-2}: {@code JdiAttachment.frozen} suspends the whole
 * target, runs, and resumes it - on every path, including a thrown one. A leaked {@code
 * vm.suspend()} has no diagnostic of its own ({@code idle-reads.adoc}'s own Traps section): the
 * target simply stops, forever. The oracle here is indirect but load-bearing - after a frozen
 * read throws, {@code park} must still be able to observe a quiescent instant, which is only
 * possible if the fixture's own worker thread is actually running again to produce one.
 */
@ExtendWith(FixtureServiceExtension.class)
@Timeout(value = 30, unit = TimeUnit.SECONDS)
class JdiAttachmentFrozenIT {

    @Test
    void aFrozenReadSuspendsAndResumesAroundOrdinaryWork(FixtureServiceHandle handle) {
        AttachOutcome outcome = JdiAttachment.attach("127.0.0.1", handle.port(), Duration.ofSeconds(5));
        assertThat(outcome).isInstanceOf(AttachOutcome.Attached.class);
        JdiAttachment attachment = ((AttachOutcome.Attached) outcome).attachment();

        try {
            String result = attachment.frozen(() -> "ok");
            assertThat(result).isEqualTo("ok");

            // The target must still be alive and able to offer an ordinary park - proof the
            // suspension was released rather than merely surviving one round trip.
            attachment.park(Duration.ofSeconds(5), thread -> null);
        } finally {
            attachment.close();
        }
    }

    @Test
    void aFrozenReadThatThrowsStillResumesTheTarget(FixtureServiceHandle handle) {
        AttachOutcome outcome = JdiAttachment.attach("127.0.0.1", handle.port(), Duration.ofSeconds(5));
        assertThat(outcome).isInstanceOf(AttachOutcome.Attached.class);
        JdiAttachment attachment = ((AttachOutcome.Attached) outcome).attachment();

        try {
            assertThatThrownBy(() -> attachment.frozen(() -> {
                throw new RuntimeException("boom");
            })).hasMessage("boom");

            // If the suspension leaked, the fixture's own worker thread is frozen forever and no
            // further endOperation exit is ever generated - this park would time out at its own
            // bound (2000-3000 ms, Q-18's own measured shape) rather than succeed quickly.
            attachment.park(Duration.ofSeconds(5), thread -> null);
        } finally {
            attachment.close();
        }
    }
}
