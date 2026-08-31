package dev.kierat.drlshell;

import java.io.PrintWriter;
import java.util.List;

import dev.kierat.drlshell.render.JsonRenderer;
import dev.kierat.drlshell.render.TextRenderer;

/**
 * The non-interactive read loop (US-35) — {@link InteractiveDriver}'s sibling, not a flag on
 * it (`docs/constitution.adoc` `P-9`: script mode is not a degraded interactive one). No
 * {@code Terminal}, no {@code LineReader}, no banner, no prompt: {@code DrlShell.call()}
 * reads a script's or a pipe's lines before this class ever sees them, and this class drives
 * {@link ScriptRunner#replay} over them, rendering each completed unit's own {@link Outcome}
 * through the same {@link TextRenderer} {@link InteractiveDriver} uses.
 *
 * <p>Calls {@link Shell#disableConfirmations()} once, before the first line runs — the
 * milestone plan's own `<<confirmation>>` fix: a script line that would ask {@code
 * D-21}'s own pending question is refused outright here, never left to consume this class's
 * own next line.
 *
 * <p>{@code colorEnabled} is always {@code false}: script output is redirected or piped by
 * construction, and nothing in `US-36`'s own colour story claims otherwise for this path.
 */
final class ScriptDriver {

    private final Shell shell;
    private final String sourceName;
    private final List<String> lines;
    private final boolean keepGoing;
    private final PrintWriter out;
    private final PrintWriter err;
    private final boolean quiet;
    private final OutputFormat format;

    ScriptDriver(Shell shell, String sourceName, List<String> lines, boolean keepGoing,
            PrintWriter out, PrintWriter err, boolean quiet) {
        this(shell, sourceName, lines, keepGoing, out, err, quiet, OutputFormat.TEXT);
    }

    /** US-35a: {@code format} defaults to {@link OutputFormat#TEXT} above — every pre-existing
     * call site, production and test, keeps meaning exactly what it always meant (P-11). */
    ScriptDriver(Shell shell, String sourceName, List<String> lines, boolean keepGoing,
            PrintWriter out, PrintWriter err, boolean quiet, OutputFormat format) {
        this.shell = shell;
        this.sourceName = sourceName;
        this.lines = lines;
        this.keepGoing = keepGoing;
        this.out = out;
        this.err = err;
        this.quiet = quiet;
        this.format = format;
    }

    /** @return {@code 0} if every unit succeeded, {@code 1} if any failed (US-35). */
    int run() {
        shell.disableConfirmations();
        boolean[] anyFailed = {false};

        ScriptRunner.replay(lines, shell::execute, shell::isPending, (fileLine, outcome) -> {
            render(fileLine, outcome);
            if (outcome.isFailure()) {
                anyFailed[0] = true;
            }
            return keepGoing || !outcome.isFailure();
        });

        out.flush();
        err.flush();
        return anyFailed[0] ? 1 : 0;
    }

    private void render(int fileLine, Outcome outcome) {
        if (format == OutputFormat.JSON) {
            // US-35a: source/line are structured fields on the JSON object itself
            // (JsonRenderer's own two-argument form) — a text-style "file:line: " prefix would
            // not be valid JSON, and never suppressed by --quiet, the same reasoning
            // InteractiveDriver's own JSON branch states.
            String json = JsonRenderer.render(outcome, sourceName, fileLine);
            (outcome.isFailure() ? err : out).println(json);
            return;
        }
        TextRenderer.Options options = new TextRenderer.Options(
                false, quiet, TextRenderer.DEFAULT_TABLE_WIDTH, shell.stackTraceOnRequest());
        TextRenderer.render(outcome, options).ifPresent(text -> {
            if (outcome.isFailure()) {
                err.println(sourceName + ":" + fileLine + ": " + text);
            } else {
                out.println(text);
            }
        });
    }
}
