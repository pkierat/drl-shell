package dev.kierat.drlshell.spi;

/**
 * The engine understood the request and declined it - one third of the vocabulary {@code Q-5}
 * requires ("unsupported", "refused" and "disconnected" stay three different things). Unlike
 * "unsupported" ({@link Engine#supports(Primitive)} answered as data, per {@code d-unsupported}),
 * a refusal is genuinely exceptional: the operation exists and is offered, but this particular
 * request is not permitted (a write policy, a permission, a precondition the connector enforces).
 *
 * <p>Never thrown by a {@code default} method - every default declines by returning an
 * empty-or-absent value, never by throwing. Thrown only by a concrete {@link Engine}
 * implementation that has something to refuse.
 */
public final class EngineRefusedException extends RuntimeException {

    public EngineRefusedException(String message) {
        super(message);
    }
}
