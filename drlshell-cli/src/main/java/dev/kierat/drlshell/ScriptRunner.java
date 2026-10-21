package dev.kierat.drlshell;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

/**
 * The replay primitive: feed a named source's lines through an already-built {@link Shell},
 * one at a time, and report which DRL definitions succeeded, which failed, and where each
 * began - leaving no pending buffer behind at the end, whatever the input.
 *
 * <p>Deliberately takes function references, not a {@link Shell} - {@code executor} is
 * {@code Shell::execute}, {@code isPending} is {@code Shell::isPending} - the same
 * narrow-interface discipline every {@code ShellCommand} in this project already follows.
 * This class therefore knows nothing about files, terminals or streams: {@code OpenCommand}
 * supplies lines already read from a file; a non-interactive driver supplies lines already
 * read from a script or a pipe, and needs nothing more from this class than {@code
 * OpenCommand} does.
 *
 * <p><b>How a line is judged a command versus a DRL definition.</b> Not by inspecting the
 * {@link Outcome} it produced - that would mean enumerating every command-shaped {@code
 * Outcome} variant here, a list that silently goes stale the next time one is added.
 * Instead: the very first line of a unit - the line submitted while {@code isPending} was
 * still {@code false} - is a command if and only if it starts with {@code /},
 * {@code InputClassifier}'s own founding rule, applied here rather than re-derived. A
 * command's own outcome still runs and is reported exactly as it would be if typed; it is
 * simply not tallied into {@code succeeded}/{@code failed} (the summary counts DRL
 * definitions only).
 */
public final class ScriptRunner {

    /**
     * One DRL definition that failed - {@code fileLine} is where it began in the source,
     * {@code diagnostics} its own ordinary compile diagnostics, unmerged with the file's own
     * line numbering. Mapped to {@link Outcome.FileLoadFailure} by {@code OpenCommand}, kept
     * as its own type here so this class does not depend on {@code Outcome}'s public shape
     * beyond what it reads out of one.
     */
    public record Failure(int fileLine, List<Outcome.Diagnostic> diagnostics) {}

    public record Result(int succeeded, int failed, List<Failure> failures) {}

    private ScriptRunner() {
    }

    /**
     * @param lines the source's lines, in order, 1-indexed for reporting purposes by their
     *     position in this list
     * @param executor {@code Shell::execute}, or an equivalent test double
     * @param isPending {@code Shell::isPending} - read before and after every line, since a
     *     multi-line definition's own start is the line submitted while this was still
     *     {@code false}, not the line that later completes it
     */
    public static Result run(List<String> lines, Function<String, Optional<Outcome>> executor,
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
                // a command's own outcome - none of these are a DRL definition to tally.
                continue;
            }

            Outcome outcome = result.get();
            if (outcome.isFailure()) {
                failed++;
                failures.add(new Failure(currentStartLine, diagnosticsOf(outcome)));
            } else {
                succeeded++;
            }
        }

        // Something is still pending at end of input: either a genuinely unterminated
        // definition (nothing was ever submitted to the engine for it), or a confirmation
        // left over from the last /command that nobody here can answer - Shell.isPending()
        // means either. /cancel is Shell's own one way to abandon either kind, and must run
        // regardless: left pending, the next line fed to this Shell after run() returns would
        // be read as this abandoned unit's own continuation.
        if (isPending.getAsBoolean()) {
            executor.apply("/cancel");
            // The command flag tells the two apart with no new state: a DRL construct's first
            // line never starts with "/", so it stays false throughout a genuinely unterminated
            // buffer, and only a command can leave a confirmation pending. Reporting a fabricated
            // "unexpected end of file" for the confirmation case named the wrong problem
            // outright - the command's own outcome already ran and was correctly left uncounted.
            if (!currentIsCommand) {
                failed++;
                failures.add(new Failure(currentStartLine, List.of(new Outcome.Diagnostic(
                        null, "unexpected end of file: this definition was never completed",
                        0, null, ""))));
            }
        }

        return new Result(succeeded, failed, failures);
    }

    /**
     * The diagnostics a failed unit's outcome carries. A rejection and a failed type
     * redefinition already carry a real, located list, and a refresh carries its own failure's. Every other failure a non-command line can
     * produce is translated into one synthetic, unlocated diagnostic carrying that outcome's own
     * message, rather than silently dropped.
     *
     * <p>That matters because the check this replaced named two outcome types by hand and
     * predated the general failure signal, so a line reported as not-a-definition, or one
     * reaching the internal-error backstop, used to be counted as a success with no diagnostic at
     * all. A branch nobody has named explicitly still gets a real, if generic, message - never
     * nothing.
     */
    private static List<Outcome.Diagnostic> diagnosticsOf(Outcome outcome) {
        return switch (outcome) {
            case Outcome.Rejected rejected -> rejected.diagnostics();
            case Outcome.TypeRedefinitionFailed typeFailed -> typeFailed.diagnostics();
            case Outcome.WorkingMemoryRefreshed refreshed -> diagnosticsOf(refreshed.inner());
            case Outcome.NotADefinition(var input) -> List.of(new Outcome.Diagnostic(
                    null, "'" + input + "' is not a DRL definition.", 0, null, ""));
            case Outcome.InternalError(var input, var cause) -> List.of(new Outcome.Diagnostic(
                    null, "an internal error occurred processing: " + input + " ("
                            + cause.getClass().getSimpleName() + ": " + cause.getMessage() + ")",
                    0, null, ""));
            case Outcome.ImportRebindingRefused refused -> List.of(new Outcome.Diagnostic(
                    null, refused.name() + " is already bound to " + refused.boundFullyQualifiedName()
                            + "  [snippet " + refused.boundSnippetId() + "]", 0, null, ""));
            default -> List.of(new Outcome.Diagnostic(
                    null, outcome.getClass().getSimpleName() + ": " + outcome, 0, null, ""));
        };
    }

    /**
     * Called back once for every completed unit - a command or a DRL definition - with the
     * file line it began on and the {@link Outcome} it produced. Return {@code false} to stop
     * the replay immediately ("execution stops at the first failure unless {@code
     * --keep-going}"); {@code true} to continue.
     */
    @FunctionalInterface
    public interface UnitHandler {
        boolean onUnit(int fileLine, Outcome outcome);
    }

    /**
     * {@link #run}'s sibling for a caller that must render each unit as it completes and may
     * need to stop early - additive, not a replacement: {@link #run} is untouched, and
     * {@code /open} keeps calling it exactly as before.
     *
     * <p>Unlike {@link #run}, this method does not distinguish a command from a DRL
     * definition - it hands every completed {@link Outcome} to {@code handler} and lets the
     * caller decide what a failure means (typically via {@link Outcome#isFailure()}), since
     * "a line fails to compile or a rule throws" covers both kinds of line, where {@link #run}'s
     * own summary deliberately covered DRL definitions alone.
     *
     * @param lines the source's lines, in order, 1-indexed for reporting purposes
     * @param executor {@code Shell::execute}, or an equivalent test double
     * @param isPending {@code Shell::isPending}
     * @param handler called once per completed unit; a {@code false} return stops the replay
     */
    public static void replay(List<String> lines, Function<String, Optional<Outcome>> executor,
            BooleanSupplier isPending, UnitHandler handler) {
        int currentStartLine = 0;
        // Tracked for the end-of-input check alone. Every completed unit, command or
        // definition, still reaches the handler exactly as before, so this method's "does not
        // distinguish a command from a DRL definition" contract is unchanged.
        boolean currentIsCommand = false;

        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            int fileLine = i + 1;
            if (!isPending.getAsBoolean()) {
                currentStartLine = fileLine;
                currentIsCommand = line.strip().startsWith("/");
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
            // A confirmation left pending by the last command - an edit whose replayed content
            // ends in a /drop, say - is cancelled above like any other pending state, but it is
            // not a fabricated "unexpected end of file": the command's own outcome already
            // reached the handler once, correctly, when it first ran.
            if (!currentIsCommand) {
                handler.onUnit(currentStartLine, new Outcome.Rejected(List.of(new Outcome.Diagnostic(
                        null, "unexpected end of file: this definition was never completed",
                        0, null, ""))));
            }
        }
    }
}
