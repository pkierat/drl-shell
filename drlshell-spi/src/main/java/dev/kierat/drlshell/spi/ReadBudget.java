package dev.kierat.drlshell.spi;

import java.util.OptionalInt;

/**
 * The ambient read budget a connector that bounds its listings may consult: how many facts the
 * author has agreed one listing may read, set by the shell around one command's dispatch the way
 * {@link WaitDeadline} is, rather than carried on an {@link Engine} signature. A budget is one
 * transport's answer to its own per-fact cost, so a connector with no such cost never looks.
 *
 * <p>{@link #current()} answers empty when nothing was set, which a connector reads as "use my own
 * default". The shell clears it in the {@code finally} that set it: a raise is for one command, and
 * one left set would quietly apply to the next.
 */
public final class ReadBudget {

    private static final ThreadLocal<Integer> CURRENT = new ThreadLocal<>();

    private ReadBudget() {
    }

    /** Sets the ambient budget for whatever this thread does next, until {@link #clear()}. */
    public static void set(int maxFacts) {
        CURRENT.set(maxFacts);
    }

    /** Reverses {@link #set(int)} - always called from the same {@code finally} that set it. */
    public static void clear() {
        CURRENT.remove();
    }

    /** The budget in effect right now, if any was set for this thread. */
    public static OptionalInt current() {
        Integer maxFacts = CURRENT.get();
        return maxFacts == null ? OptionalInt.empty() : OptionalInt.of(maxFacts);
    }
}
