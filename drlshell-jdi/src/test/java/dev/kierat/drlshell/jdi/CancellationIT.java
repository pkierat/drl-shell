package dev.kierat.drlshell.jdi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.EnumSet;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import dev.kierat.drlshell.jdi.fixture.FixtureServiceHandle;
import dev.kierat.drlshell.spi.Engine;
import dev.kierat.drlshell.spi.EngineCancelledException;
import dev.kierat.drlshell.spi.EngineIdleException;
import dev.kierat.drlshell.spi.Primitive;

/**
 * {@code T-3} of {@code docs/tasks/M23/waiting-for-a-service.adoc}: <b>cancelling a wait is not
 * the same as discovering the service is idle,</b> and the JDI transport is where confusing them
 * does real damage.
 *
 * <p>A connector that waits learns it was cancelled as an {@link InterruptedException}. Before
 * this task, {@code Park.waitForEvents} turned that into {@link EngineIdleException} - the one
 * exception {@code JdiEngine.facts}/{@code fact} treat as permission to fall through to a
 * <em>frozen</em> read, which calls {@code vm.suspend()} on the target. So the keystroke meaning
 * "stop bothering the service" suspended every thread in it instead, and then answered with facts
 * as though nothing had happened.
 *
 * <p>Latent rather than live when it was found: nothing interrupts the shell's own thread today,
 * because {@code InteractiveDriver.interrupt()} reaches {@code Shell.haltFiring()}, which is a
 * no-op for an attached session. It stops being latent the moment an interactive wait becomes
 * interruptible, which is what {@code Q-22} proposes - so it is closed first, before anything
 * can reach it.
 *
 * <p>Both tests arm the interrupt by setting the calling thread's own flag before the call: a
 * blocking {@code EventQueue.remove}/{@code Thread.sleep} throws {@link InterruptedException}
 * immediately when the flag is already set, which is the same path a real Ctrl-C takes without
 * needing a second thread to race against.
 */
@Timeout(value = 90, unit = TimeUnit.SECONDS)
class CancellationIT {

    private static final int WINDOW_SIZE = 5;
    private static final long ACTIVE_FOR_MILLIS = WINDOW_SIZE * 2L + 500;

    private FixtureServiceHandle handle;
    private JdiAttachment attachment;

    @AfterEach
    void detach() {
        if (attachment != null) {
            attachment.close();
        }
        if (handle != null) {
            handle.close();
        }
        // Never leave a set flag behind for the next test on this thread.
        Thread.interrupted();
    }

    /**
     * <b>The fixture must be idle for this to test anything.</b> Against a busy one the park
     * never blocks - an event is already waiting - so the interrupt flag is never observed and
     * the park simply succeeds, which is correct: a wait that did not happen cannot be cancelled.
     * Measured that way first, and it is the reason this test does not use a busy fixture.
     */
    @Test
    void aCancelledParkIsReportedAsCancelledRatherThanAsAnIdleService() throws Exception {
        attachToFixtureThatGoesIdle();
        sleepUninterruptibly(Duration.ofMillis(ACTIVE_FOR_MILLIS + 1500));

        // From another thread, which is where a Ctrl-C handler actually runs.
        Thread canceller = new Thread(() -> {
            sleepUninterruptibly(Duration.ofMillis(300));
            attachment.requestCancellation();
        });
        canceller.start();

        long startNanos = System.nanoTime();
        assertThatThrownBy(() -> attachment.park(Duration.ofSeconds(5), thread -> thread))
                .isInstanceOf(EngineCancelledException.class)
                .isNotInstanceOf(EngineIdleException.class);
        canceller.join();
        // A cancellation must also be *prompt*: reported when the interrupt is seen, not after
        // the wait bound it was meant to cut short has elapsed anyway.
        assertThat(Duration.ofNanos(System.nanoTime() - startNanos))
                .as("a cancelled park returns promptly rather than serving out its own bound")
                .isLessThan(Duration.ofSeconds(1));
    }

    /**
     * The half that matters. Against a genuinely idle target the park cannot succeed, so this is
     * exactly the call {@code d-order} routes onward to a frozen read - and a cancellation must
     * stop it there rather than licensing it.
     */
    @Test
    void aCancelledReadDoesNotFallThroughToFreezingTheTarget() throws Exception {
        attachToFixtureThatGoesIdle();
        JdiEngine engine = new JdiEngine(attachment, EnumSet.allOf(Primitive.class), Capability.Mode.READ_ONLY);
        sleepUninterruptibly(Duration.ofMillis(ACTIVE_FOR_MILLIS + 1500));

        // During the call, not before it: park() consumes any standing cancellation as it starts,
        // so that a Ctrl-C nobody was waiting for cannot kill the *next* command instead. 50 ms
        // in, which has to be comfortably inside FALLBACK_PARK_TIMEOUT - a read's park is bounded
        // at 250 ms, not at DEFAULT_PARK_TIMEOUT, precisely because it has a frozen read to fall
        // through to. Cancelling after that bound would prove nothing: the park would already
        // have ended on its own.
        Thread canceller = new Thread(() -> {
            sleepUninterruptibly(Duration.ofMillis(50));
            attachment.requestCancellation();
        });
        canceller.start();

        assertThatThrownBy(() -> engine.facts(null))
                .as("a cancelled read must not be answered by suspending the target")
                .isInstanceOf(EngineCancelledException.class);
        canceller.join();
    }

    /**
     * {@code M24 T-2} of {@code docs/tasks/M24/waiting-and-watching.adoc}: {@code
     * JdiEngine.cancel()} is the connector-side half of {@code Shell.haltFiring()}'s new routing
     * - proves it reaches {@link JdiAttachment#requestCancellation()} rather than being a second,
     * unwired no-op sitting next to the one {@link Engine#cancel()}'s own default already is.
     */
    @Test
    void engineCancelReachesTheAttachmentsCancellationFlag() throws Exception {
        attachToFixtureThatGoesIdle();
        JdiEngine engine = new JdiEngine(attachment, EnumSet.allOf(Primitive.class), Capability.Mode.READ_ONLY);
        sleepUninterruptibly(Duration.ofMillis(ACTIVE_FOR_MILLIS + 1500));

        Thread canceller = new Thread(() -> {
            sleepUninterruptibly(Duration.ofMillis(300));
            engine.cancel();
        });
        canceller.start();

        long startNanos = System.nanoTime();
        assertThatThrownBy(() -> attachment.park(Duration.ofSeconds(5), thread -> thread))
                .isInstanceOf(EngineCancelledException.class);
        canceller.join();
        assertThat(Duration.ofNanos(System.nanoTime() - startNanos))
                .as("a cancellation reached through Engine.cancel() returns promptly")
                .isLessThan(Duration.ofSeconds(1));
    }

    /**
     * The measurement that decided the mechanism, kept because the design depends on it and
     * nothing else in this project would notice if a future JDK changed it.
     *
     * <p><b>JDI silently clears the calling thread's interrupt flag</b> on any call that actually
     * round-trips to the target - its own packet layer waits for a reply and swallows the {@link
     * InterruptedException}. A call answered from JDI's own caches leaves the flag alone, which is
     * what makes this so easy to miss: it looks like it works, until the first call that goes to
     * the wire. Together with {@code EventQueue.remove} not throwing on a pre-set flag either,
     * that is why {@link JdiAttachment#requestCancellation()} exists at all.
     */
    @Test
    void jdiSilentlyClearsTheCallingThreadsInterruptFlag() throws Exception {
        attachToFixtureThatGoesIdle();
        Thread current = Thread.currentThread();

        current.interrupt();
        assertThat(current.isInterrupted()).as("the flag this test just set").isTrue();

        attachment.virtualMachine().allThreads();

        assertThat(current.isInterrupted())
                .as("JDI ate the interrupt flag during a call that went to the wire")
                .isFalse();
    }

    private void attachToFixtureThatGoesIdle() throws Exception {
        handle = FixtureServiceHandle.start(2, WINDOW_SIZE, ACTIVE_FOR_MILLIS);
        attach();
    }

    private void attach() {
        AttachOutcome outcome = JdiAttachment.attach("127.0.0.1", handle.port(), Duration.ofSeconds(10));
        assertThat(outcome).isInstanceOf(AttachOutcome.Attached.class);
        attachment = ((AttachOutcome.Attached) outcome).attachment();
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
