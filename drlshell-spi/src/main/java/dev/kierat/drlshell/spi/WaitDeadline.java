package dev.kierat.drlshell.spi;

import java.time.Duration;
import java.util.Optional;

/**
 * The ambient bound a connector that parks may consult, set by the shell around one command's
 * dispatch rather than threaded through every {@link Engine} signature as a parameter.
 *
 * <p>{@link #current()} answers empty when nothing was set - a connector that cares reads that as
 * "no override, use my own default"; one that does not care never has to look at all. The shell
 * clears this once per command dispatch, in a {@code finally} - a value left set would leak into
 * the next command's own, unrelated wait.
 */
public final class WaitDeadline {

    private static final ThreadLocal<Duration> CURRENT = new ThreadLocal<>();

    private WaitDeadline() {
    }

    /** Sets the ambient deadline for whatever this thread does next, until {@link #clear()}. */
    public static void set(Duration deadline) {
        CURRENT.set(deadline);
    }

    /** Reverses {@link #set(Duration)} - always called from the same {@code finally} that set it. */
    public static void clear() {
        CURRENT.remove();
    }

    /** The deadline in effect right now, if any was set for this thread. */
    public static Optional<Duration> current() {
        return Optional.ofNullable(CURRENT.get());
    }
}
