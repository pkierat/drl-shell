package dev.kierat.drlshell.spi;

/**
 * The author asked this shell to stop waiting - the fourth thing that can end an engine call, and
 * deliberately not one of {@code Q-5}'s three, because it is not something the engine did at all.
 *
 * <p><b>Why it cannot be an {@link EngineIdleException}.</b> A connector that waits for the
 * service to do something learns it was cancelled as an {@link InterruptedException} on whatever
 * thread it was waiting on, and the obvious thing to do with one - report the wait as over - maps
 * it onto "the service looks idle". Those are opposite claims, and the JDI transport is where the
 * difference bites: {@code JdiEngine.facts}/{@code fact} treat {@link EngineIdleException} as
 * permission to fall through to a <em>frozen</em> read ({@code d-order}), which suspends every
 * thread in the target. Reporting a cancellation as idleness therefore makes a keystroke that
 * means "stop bothering the service" into one that stop-the-worlds it - and then answers as
 * though nothing had happened. {@code CancellationIT} pins both halves.
 *
 * <p>Never thrown by a {@code default} method on {@link Engine}, for the identical reason the
 * other three are not: an engine that never waits can never be cancelled mid-wait.
 */
public final class EngineCancelledException extends RuntimeException {

    public EngineCancelledException(String message) {
        super(message);
    }
}
