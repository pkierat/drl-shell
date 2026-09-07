package dev.kierat.drlshell.spi;

/**
 * {@code Q-10}'s own new obligation: a park is reached by the service doing work, so a service
 * doing none never offers one - the wait for a quiescent instant needs a bound, or a quiet
 * service hangs a command that looks like it is thinking forever. The <em>bound itself is the
 * connector's own business</em> (how long is reasonable is transport- and deployment-specific);
 * this exception is what a connector throws when it gives up waiting, so the shell can report
 * "the service is idle" - a specific, true statement - rather than either hanging or rendering
 * the timeout as an internal error.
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
