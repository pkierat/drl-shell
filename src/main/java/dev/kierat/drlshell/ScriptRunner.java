package dev.kierat.drlshell;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

/**
 * The replay primitive {@code docs/tasks/M6/milestone-a-reproducible-session.adoc}'s own
 * "New architecture" table names: feed a named source's lines through an already-built
 * {@link Shell}, one at a time, and report which DRL definitions succeeded, which failed,
 * and where each began — leaving no pending buffer behind at the end, whatever the input.
 *
 * <p>Deliberately takes function references, not a {@link Shell} — {@code executor} is
 * {@code Shell::execute}, {@code isPending} is {@code Shell::isPending} — the same
 * narrow-interface discipline every {@link ShellCommand} in this project already follows
 * (D-8). This class therefore knows nothing about files, terminals or streams: {@code
 * OpenCommand} (US-30) supplies lines already read from a file; a later non-interactive
 * driver (US-35) supplies lines already read from a script or a pipe, and needs nothing
 * more from this class than {@code OpenCommand} does.
 *
 * <p><b>How a line is judged a command versus a DRL definition.</b> Not by inspecting the
 * {@link Outcome} it produced — that would mean enumerating every command-shaped {@code
 * Outcome} variant here, a list that silently goes stale the next time one is added.
 * Instead: the very first line of a unit — the line submitted while {@code isPending} was
 * still {@code false} — is a command if and only if it starts with {@code /},
 * {@code InputClassifier}'s own founding rule, applied here rather than re-derived. A
 * command's own outcome still runs and is reported exactly as it would be if typed; it is
 * simply not tallied into {@code succeeded}/{@code failed} (`docs/user-stories.adoc`'s own
 * US-30 amendment: the summary counts DRL definitions only).
 */
final class ScriptRunner {

    /**
     * One DRL definition that failed — {@code fileLine} is where it began in the source,
     * {@code diagnostics} its own ordinary compile diagnostics (US-15, C-4), unmerged with
     * the file's own line numbering (P-10). Mapped to {@link Outcome.FileLoadFailure} by
     * {@code OpenCommand}, kept as its own type here so this class does not depend on
     * {@code Outcome}'s public shape beyond what it reads out of one.
     */
    record Failure(int fileLine, List<Outcome.Diagnostic> diagnostics) {}

    record Result(int succeeded, int failed, List<Failure> failures) {}

    private ScriptRunner() {
    }

    /**
     * @param lines the source's lines, in order, 1-indexed for reporting purposes by their
     *     position in this list
     * @param executor {@code Shell::execute}, or an equivalent test double
     * @param isPending {@code Shell::isPending} — read before and after every line, since a
     *     multi-line definition's own start is the line submitted while this was still
     *     {@code false}, not the line that later completes it
     */
    static Result run(List<String> lines, Function<String, Optional<Outcome>> executor,
            BooleanSupplier isPending) {
        int succeeded = 0;
        int failed = 0;
        List<Failure> failures = new ArrayList<>();
        int currentStartLine = 0;
        boolean currentIsCommand = false;

        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            int fileLine = i + 1;
            if (!isPending.getAsBoolean()) {
                currentStartLine = fileLine;
                currentIsCommand = line.strip().startsWith("/");
            }

            Optional<Outcome> result = executor.apply(line);
            if (result.isEmpty() || currentIsCommand) {
                // Still buffering, a skipped comment/blank/package line (both return empty
                // with isPending() staying false, so the next line starts a fresh unit), or
                // a command's own outcome — none of these are a DRL definition to tally.
                continue;
            }

            Outcome outcome = result.get();
            if (outcome instanceof Outcome.Rejected rejected) {
                failed++;
                failures.add(new Failure(currentStartLine, rejected.diagnostics()));
            } else if (outcome instanceof Outcome.TypeRedefinitionFailed typeFailed) {
                failed++;
                failures.add(new Failure(currentStartLine, typeFailed.diagnostics()));
            } else {
                succeeded++;
            }
        }

        // An unterminated definition at end of input: nothing was ever submitted to the
        // engine for it, so there is no engine diagnostic to report — only the fact that the
        // file ended too soon (US-30, its own "reject a missing entry"-shaped honesty: state
        // what actually happened rather than inventing a compile error that never occurred).
        // /cancel is Shell's own only way to abandon a pending buffer (D-21's own precedent
        // for a paused, resolvable state) — left pending here, the next line fed to this
        // Shell after run() returns would be read as this abandoned definition's own
        // continuation.
        if (isPending.getAsBoolean()) {
            executor.apply("/cancel");
            failed++;
            failures.add(new Failure(currentStartLine, List.of(new Outcome.Diagnostic(
                    null, "unexpected end of file: this definition was never completed",
                    0, null, ""))));
        }

        return new Result(succeeded, failed, failures);
    }

    /**
     * Called back once for every completed unit — a command or a DRL definition — with the
     * file line it began on and the {@link Outcome} it produced. Return {@code false} to stop
     * the replay immediately (US-35's own "execution stops at the first failure unless
     * {@code --keep-going}"); {@code true} to continue.
     */
    @FunctionalInterface
    interface UnitHandler {
        boolean onUnit(int fileLine, Outcome outcome);
    }

    /**
     * {@link #run}'s sibling for a caller that must render each unit as it completes and may
     * need to stop early (US-35) — additive, not a replacement: {@link #run} is untouched, and
     * {@code /open} (US-30) keeps calling it exactly as before (P-11).
     *
     * <p>Unlike {@link #run}, this method does not distinguish a command from a DRL
     * definition — it hands every completed {@link Outcome} to {@code handler} and lets the
     * caller decide what a failure means (typically via {@link Outcome#isFailure()}), since
     * US-35's own "a line fails to compile or a rule throws" covers both kinds of line, where
     * US-30's own summary deliberately covered DRL definitions alone.
     *
     * @param lines the source's lines, in order, 1-indexed for reporting purposes
     * @param executor {@code Shell::execute}, or an equivalent test double
     * @param isPending {@code Shell::isPending}
     * @param handler called once per completed unit; a {@code false} return stops the replay
     */
    static void replay(List<String> lines, Function<String, Optional<Outcome>> executor,
            BooleanSupplier isPending, UnitHandler handler) {
        int currentStartLine = 0;

        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            int fileLine = i + 1;
            if (!isPending.getAsBoolean()) {
                currentStartLine = fileLine;
            }

            Optional<Outcome> result = executor.apply(line);
            if (result.isEmpty()) {
                continue;
            }
            if (!handler.onUnit(currentStartLine, result.get())) {
                return;
            }
        }

        if (isPending.getAsBoolean()) {
            executor.apply("/cancel");
            handler.onUnit(currentStartLine, new Outcome.Rejected(List.of(new Outcome.Diagnostic(
                    null, "unexpected end of file: this definition was never completed",
                    0, null, ""))));
        }
    }
}
