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
import dev.kierat.drlshell.spi.EngineUnavailableException;

/**
 * {@code T-2}: the transport's two ends, opened and lost, both ordinary named results - against
 * the real fixture service, over a real socket ({@code d-real}). Class-level {@link Timeout}: a
 * mistake in a park (an event request left enabled across an invocation, {@code Q-18}'s own
 * measured hazard) hangs rather than throws, so a bug here must fail the build promptly, not
 * wedge it.
 */
@ExtendWith(FixtureServiceExtension.class)
@Timeout(value = 30, unit = TimeUnit.SECONDS)
class JdiAttachmentIT {

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);

    @Test
    void attachingToTheFixtureSucceeds(FixtureServiceHandle handle) {
        AttachOutcome outcome = JdiAttachment.attach("127.0.0.1", handle.port(), CONNECT_TIMEOUT);

        assertThat(outcome).isInstanceOfSatisfying(AttachOutcome.Attached.class, attached -> {
            assertThat(attached.attachment().stillHasExactlyOneSessionInstance()).isTrue();
            attached.attachment().close();
        });
    }

    @Test
    void attachingToAClosedPortIsRefusedWithAReasonRatherThanThrowing() {
        int closedPort = findAClosedPort();

        AttachOutcome outcome = JdiAttachment.attach("127.0.0.1", closedPort, Duration.ofSeconds(2));

        assertThat(outcome).isInstanceOfSatisfying(AttachOutcome.Refused.class,
                refused -> assertThat(refused.reason()).isNotBlank());
    }

    @Test
    void killingTheFixtureMidSessionTurnsTheNextCallIntoEngineUnavailable(FixtureServiceHandle handle) {
        AttachOutcome outcome = JdiAttachment.attach("127.0.0.1", handle.port(), CONNECT_TIMEOUT);
        JdiAttachment attachment = ((AttachOutcome.Attached) outcome).attachment();

        handle.stopAndAwaitReport();

        assertThatThrownBy(attachment::stillHasExactlyOneSessionInstance)
                .isInstanceOf(EngineUnavailableException.class);
    }

    private static int findAClosedPort() {
        try (java.net.ServerSocket socket = new java.net.ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
        // the socket is closed the moment the try-with-resources block ends, freeing the port
        // while making it very unlikely anything else grabs it before the assertion below runs
    }
}
