package dev.kierat.drlshell;

import java.io.PrintWriter;
import java.util.List;

import dev.kierat.drlshell.render.OutcomeRenderer;
import dev.kierat.drlshell.render.TextRenderer;

/**
 * The non-interactive read loop - {@link InteractiveDriver}'s sibling, not a flag on it: script
 * mode is not a degraded interactive one. No {@code Terminal}, no {@code LineReader}, no
 * banner, no prompt: {@code DrlShell.call()} reads a script's or a pipe's lines before this
 * class ever sees them, and this class drives {@link ScriptRunner#replay} over them, rendering
 * each completed unit's own {@link Outcome} through the same {@link OutcomeRenderer}
 * {@link InteractiveDriver} uses - the located form of it, so a failure carries the source name
 * and line the unit began on.
 *
 * <p><b>Driven through a {@link SessionRouter}, not a bare {@link Shell}</b> ({@code T-8}) - a
 * script line addressed with {@code --session}, or one that runs {@code /session new}/{@code
 * /session <id|alias>}, works exactly as it would typed interactively. {@code isPending} reads
 * whichever session is <em>current at that moment</em>, fresh on every line - a script that
 * switches sessions mid-run buffers a multi-line definition against the newly current one, the
 * same per-session pending state {@code Shell} itself already keeps. {@link ScriptRunner}'s own
 * structural command-versus-definition judgment ({@code line.strip().startsWith("/")}) needs no
 * change: an addressed command line still starts with {@code /}, address and all.
 *
 * <p>Calls {@code disableConfirmations()} once, before the first line runs - shell-wide ({@code
 * T-1}'s hoist), so it reaches every session this run creates, not only the one live at start: a
 * script line that would ask a pending-confirmation question is refused outright here, never
 * left to consume this class's own next line.
 *
 * <p>{@code colorEnabled} is always {@code false}: script output is redirected or piped by
 * construction.
 */
final class ScriptDriver {

    private final SessionRouter router;
    private final String sourceName;
    private final List<String> lines;
    private final boolean keepGoing;
    private final PrintWriter out;
    private final PrintWriter err;
    private final OutcomeRenderer renderer;

    ScriptDriver(SessionRouter router, String sourceName, List<String> lines, boolean keepGoing,
            PrintWriter out, PrintWriter err, boolean quiet) {
        this(router, sourceName, lines, keepGoing, out, err, quiet, OutputFormat.TEXT);
    }

    /** {@code format} defaults to {@link OutputFormat#TEXT} above - every pre-existing call
     * site, production and test, keeps meaning exactly what it always meant. */
    ScriptDriver(SessionRouter router, String sourceName, List<String> lines, boolean keepGoing,
            PrintWriter out, PrintWriter err, boolean quiet, OutputFormat format) {
        this.router = router;
        this.sourceName = sourceName;
        this.lines = lines;
        this.keepGoing = keepGoing;
        this.out = out;
        this.err = err;
        // Read through, never capture: a supplier called per rendered line, rather than an
        // options value frozen here, is what makes a script's own "/set table.max-width" line
        // take effect on its own next line. table.max-width/fire.stack-trace are shell-wide
        // (T-1), so which session answers this read never matters.
        this.renderer = format.renderer(() -> new TextRenderer.Options(false, quiet,
                router.registry().currentShell().tableMaxWidth(),
                router.registry().currentShell().stackTraceOnRequest()));
    }

    /** @return {@code 0} if every unit succeeded, {@code 1} if any failed. */
    int run() {
        router.registry().currentShell().disableConfirmations();
        boolean[] anyFailed = {false};

        ScriptRunner.replay(lines, router::execute, () -> router.registry().currentShell().isPending(),
                (fileLine, outcome) -> {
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
        renderer.render(outcome, sourceName, fileLine)
                .ifPresent(text -> (outcome.isFailure() ? err : out).println(text));
    }
}
