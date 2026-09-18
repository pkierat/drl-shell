package dev.kierat.drlshell.spi;

/**
 * The service is idle: a connector that waits for a quiescent instant to read or act gave up
 * before one arrived. The bound to wait is the connector's own business - how long is reasonable
 * is transport- and deployment-specific - and this exception is what it throws when that bound
 * elapses, so the shell can report "the service is idle" rather than hanging or rendering the
 * timeout as an internal error.
 *
 * <p>Never thrown by a {@code default} method on {@link Engine}, for the identical reason {@link
 * EngineRefusedException}/{@link EngineUnavailableException} are not: an engine that never waits
 * for anything (the local one, or a connector with nothing to park on) never needs this.
 */
public final class EngineIdleException extends RuntimeException {

    public EngineIdleException(String message) {
        super(message);
    }
}
