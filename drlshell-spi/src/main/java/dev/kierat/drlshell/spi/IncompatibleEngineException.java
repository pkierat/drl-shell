package dev.kierat.drlshell.spi;

/**
 * A connector jar was compiled against a different shape of {@link Engine} than the one this
 * shell loaded it with. Thrown at the guarded call site that catches the raw
 * {@link AbstractMethodError}/{@link NoSuchMethodError} the JVM produces when a primitive's
 * signature changed underneath an old connector. New primitives never cause this - they arrive as
 * {@code default} methods an old connector inherits unmodified - so reaching this exception
 * always means an existing primitive's signature changed.
 *
 * <p>Reported to the author as "this connector was built for a different version of the shell,"
 * never rendered as this project's own internal error.
 */
public final class IncompatibleEngineException extends RuntimeException {

    public IncompatibleEngineException(String message, Throwable cause) {
        super(message, cause);
    }
}
