package dev.kierat.drlshell.command;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Supplier;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.Shell;
import dev.kierat.drlshell.spi.WaitDeadline;

/**
 * The plumbing every mutating command shares around {@link ConfirmationGate}: read the standing
 * policy, ask the gate, and - if the answer is "ask" - park the deferred commit in {@code Shell}
 * and hand back the question.
 *
 * <p><b>Added by {@code US-57}, which is what made the duplication matter.</b> {@code US-56}
 * shipped this same six-line dance copied into {@code /delete}, {@code /update} and {@code /drop};
 * extending it to {@code /insert}, {@code /fire} and {@code /global} would have made six copies of
 * one rule. The <em>decision</em> was already in one place ({@code ConfirmationGate.shouldAsk},
 * {@code D-28}); this puts the <em>wiring</em> there too, so a new mutating command spends one
 * line rather than a constructor's worth of suppliers and a private {@code maybeAsk} of its own.
 *
 * <p>Holds suppliers, never values: {@code hasLocalContent} and the policy are both read at the
 * moment the command runs, because {@code /set ask} can change one between two commands and a
 * session never changes the other but is entitled to be asked fresh anyway.
 */
record Confirmations(Supplier<Boolean> hasLocalContent, Supplier<String> askPolicy,
        Consumer<Supplier<Outcome>> requestConfirmation) {

    static Confirmations of(Shell shell) {
        return new Confirmations(shell::hasLocalContent, shell::askPolicy, shell::requestConfirmation);
    }

    /**
     * Runs {@code commit} now, or parks it behind a {@code yes}/{@code no} question.
     *
     * @param force    the command's own {@code --force} ({@code D-21}), which skips the question
     * @param ownReason whether the command has a reason of its own to ask, independent of the
     *                  policy - {@code /drop}'s live facts are the only one today
     * @param action   what the question says is about to happen, in the author's own terms
     * @param rows     what it is about to happen to; empty where a command genuinely cannot
     *                 preview that ({@code /fire}), which is not the same as having nothing to say
     */
    Outcome maybeAsk(boolean force, boolean ownReason, String action, List<Outcome.FactRow> rows,
            Supplier<Outcome> commit) {
        boolean ask = ConfirmationGate.shouldAsk(
                ConfirmationGate.parse(askPolicy.get()), hasLocalContent.get(), force, ownReason);
        Supplier<Outcome> deadlineAware = wrapWithAmbientDeadline(commit);
        if (!ask) {
            return deadlineAware.get();
        }
        requestConfirmation.accept(deadlineAware);
        // US-56's d-name, plus the post-M19 review's Y8: the command knows whether the session it
        // is asking about is attached; SessionRouter fills in that session's name, not this.
        return new Outcome.ConfirmationRequired(action, rows, !hasLocalContent.get());
    }

    /**
     * {@code M24 T-3}: captures {@link WaitDeadline#current()} at the moment the command asks to
     * be confirmed - still inside whatever {@code Waits.applying} scope the command's own body
     * is running in - and re-applies it whenever {@code commit} actually runs. That may be right
     * now (nothing to ask), in which case this is a redundant re-set of the identical value
     * {@code Waits.applying}'s own outer scope already holds; or it may be later, when a
     * completely different top-level {@code Shell.execute} call answers "yes" and resumes this
     * exact closure - the only case where capturing the deadline here, rather than trusting the
     * caller's own scope, matters at all.
     */
    private static Supplier<Outcome> wrapWithAmbientDeadline(Supplier<Outcome> commit) {
        Optional<Duration> deadline = WaitDeadline.current();
        if (deadline.isEmpty()) {
            return commit;
        }
        Duration bound = deadline.get();
        return () -> {
            WaitDeadline.set(bound);
            try {
                return commit.get();
            } finally {
                WaitDeadline.clear();
            }
        };
    }
}
