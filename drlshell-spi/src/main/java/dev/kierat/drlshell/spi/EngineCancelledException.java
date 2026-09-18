package dev.kierat.drlshell.spi;

/**
 * The author asked this shell to stop waiting - distinct from the engine reporting itself idle,
 * refused, or unavailable, because cancellation is not something the engine did at all.
 *
 * <p>Never thrown by a {@code default} method on {@link Engine}: an engine that never waits can
 * never be cancelled mid-wait.
 */
public final class EngineCancelledException extends RuntimeException {

    public EngineCancelledException(String message) {
        super(message);
    }
}
