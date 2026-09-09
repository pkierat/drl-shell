package dev.kierat.drlshell.jdi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

import com.sun.jdi.LongValue;
import com.sun.jdi.Method;
import com.sun.jdi.ObjectReference;
import com.sun.jdi.ThreadReference;
import com.sun.jdi.Value;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;

import dev.kierat.drlshell.jdi.fixture.FixtureServiceExtension;
import dev.kierat.drlshell.jdi.fixture.FixtureServiceHandle;
import dev.kierat.drlshell.spi.EngineIdleException;

/**
 * {@code T-4} of {@code docs/tasks/M20/jdi-machinery.adoc}: the park is entered, used and left,
 * and an idle service is reported rather than waited on. Class-level {@link Timeout} for the same
 * reason {@link JdiAttachmentIT} carries one - a reintroduced {@code Q-18} deadlock must fail the
 * build promptly, not wedge it.
 */
@ExtendWith(FixtureServiceExtension.class)
@Timeout(value = 30, unit = TimeUnit.SECONDS)
class ParkIT {

    @Test
    void parkingAgainstAWorkingFixtureInvokesGetFactCount(FixtureServiceHandle handle) {
        withAttachment(handle, attachment -> {
            long factCount = attachment.park(thread -> invokeGetFactCount(attachment, thread));
            assertThat(factCount).isGreaterThanOrEqualTo(0);
        });
    }

    @Test
    void aFixtureThatGoesQuietIsReportedIdleRatherThanHungOn() throws Exception {
        // Active (its ordinary fast period) for the first two seconds - long enough for attach's
        // own preflight to succeed - then it stops calling doOneUnitOfWork at all: endOperation
        // genuinely never exits again, which is what "idle" means here (Q-10's own distinction
        // from a dropped connection, T-2's own).
        try (FixtureServiceHandle quiescingHandle = FixtureServiceHandle.start(20, 50, 2000)) {
            withAttachment(quiescingHandle, attachment -> {
                sleepUninterruptibly(Duration.ofMillis(2500));
                assertThatThrownBy(() -> attachment.park(Duration.ofMillis(300),
                        thread -> invokeGetFactCount(attachment, thread)))
                        .isInstanceOf(EngineIdleException.class);
            });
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

    @Test
    void theRequestIsDisabledDuringInvocationSoASecondInvokeInTheSameParkDoesNotDeadlock(
            FixtureServiceHandle handle) {
        // getFactCount() is itself a method of the session class; if the exit request were still
        // armed while invoking, this second call - made from inside the same park, on the same
        // suspended thread - would raise a nested exit event and hang forever (Q-18's own
        // measured trap, reproduced first-hand while writing JdiAttachment.attach in T-2). A
        // pass within the outer timeout is what "disabled during invocation" means, verified.
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> withAttachment(handle, attachment ->
                attachment.park(thread -> {
                    long first = invokeGetFactCount(attachment, thread);
                    long second = invokeGetFactCount(attachment, thread);
                    assertThat(second).isEqualTo(first);
                    return null;
                })));
    }

    private static long invokeGetFactCount(JdiAttachment attachment, ThreadReference thread) {
        ObjectReference sessionInstance = attachment.sessionInstance();
        Method getFactCount = soleMethod(attachment, "getFactCount");
        try {
            Value result = sessionInstance.invokeMethod(thread, getFactCount, List.of(),
                    ObjectReference.INVOKE_SINGLE_THREADED);
            return ((LongValue) result).value();
        } catch (Exception e) {
            throw new IllegalStateException("could not invoke getFactCount()", e);
        }
    }

    private static Method soleMethod(JdiAttachment attachment, String name) {
        return attachment.sessionType().methodsByName(name).get(0);
    }

    private static void withAttachment(FixtureServiceHandle handle, java.util.function.Consumer<JdiAttachment> body) {
        AttachOutcome outcome = JdiAttachment.attach("127.0.0.1", handle.port(), Duration.ofSeconds(5));
        assertThat(outcome).isInstanceOf(AttachOutcome.Attached.class);
        JdiAttachment attachment = ((AttachOutcome.Attached) outcome).attachment();
        try {
            body.accept(attachment);
        } finally {
            attachment.close();
        }
    }
}
