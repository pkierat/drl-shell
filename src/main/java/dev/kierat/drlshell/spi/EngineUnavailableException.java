package dev.kierat.drlshell.spi;

/**
 * The engine cannot be reached - the second of {@code Q-5}'s three genuinely exceptional
 * failures, distinct from a {@link EngineRefusedException refusal} (the engine answered, and
 * declined) and from "unsupported" ({@link Engine#supports(Primitive)} answered as data). Thrown
 * mid-call when a connection drops, or when a session the shell was attached to has gone away
 * (the remote analogue of {@code C-21}'s discarded-session hazard).
 *
 * <p>Never thrown by a {@code default} method, for the same reason {@link EngineRefusedException}
 * is not: declining is cheap and ordinary, never exceptional.
 */
public final class EngineUnavailableException extends RuntimeException {

    public EngineUnavailableException(String message) {
        super(message);
    }

    public EngineUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
