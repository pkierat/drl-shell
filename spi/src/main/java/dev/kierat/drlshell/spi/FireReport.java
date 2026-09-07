package dev.kierat.drlshell.spi;

import java.util.List;

import org.jspecify.annotations.Nullable;

/**
 * What firing produced - completed, within whatever bound was asked for, or stopped by the
 * author's own rule code throwing ({@code C-25}: a fire-time failure runs the author's code just
 * as surely as a match does, and is not always one of the two named exception types an
 * implementation guards against). Mirrors {@code AgendaInspector.FireResult} and {@code
 * Outcome.RulesFired}/{@code Outcome.FireFailed} - this record sits between them, so the local
 * engine produces one shape and the shell maps it onto whichever {@code Outcome} the command
 * needs, per {@code Q-5}: {@code Outcome} never crosses this boundary.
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
     * function threw. {@code cause} is the underlying throwable an implementation caught under
     * {@code C-25}'s guard - a plain {@code RuntimeException} for an {@code eval()} failure, or a
     * {@code StackOverflowError} for a runaway function, neither of which is a
     * {@code ConsequenceException} or a {@code ConstraintEvaluationException}.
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
