package dev.kierat.drlshell.spi;

import java.util.List;

import org.jspecify.annotations.Nullable;

/**
 * What firing produced - completed, within whatever bound was asked for, or stopped by the
 * author's own rule code throwing.
 */
public sealed interface FireReport {

    /** Firing ran to completion or to its bound, with nothing left throwing. */
    record Completed(int total, List<RuleFiring> byRule, boolean limitReached,
            String consequenceOutput) implements FireReport {

        public Completed {
            byRule = List.copyOf(byRule);
        }
    }

    /**
     * Firing stopped because {@code ruleName}'s own consequence, constraint, or a runaway
     * function threw. {@code cause} is the underlying throwable that was caught.
     */
    record Failed(int firedBeforeFailure, List<RuleFiring> byRule, String ruleName,
            String message, @Nullable Throwable cause, String consequenceOutput)
            implements FireReport {

        public Failed {
            byRule = List.copyOf(byRule);
        }
    }

    /** One rule's share of a fire: how many of its activations fired. */
    record RuleFiring(String ruleName, int count) {}
}
