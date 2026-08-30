package dev.kierat.drlshell;

import java.io.PrintWriter;

import org.jline.reader.EndOfFileException;
import org.jline.reader.LineReader;
import org.jline.reader.UserInterruptException;
import org.jspecify.annotations.Nullable;

import dev.kierat.drlshell.render.TextRenderer;

/**
 * The interactive read-eval-print loop (US-01, US-02): reads one line through JLine, hands
 * it to {@link Shell#execute}, renders the {@link Outcome} it returns. Nothing below
 * {@code Shell.execute} knows a terminal exists (solution-design.adoc D-7) — this class, and
 * {@code DrlShell} which owns the {@code Terminal} and {@code LineReader} this class is
 * handed, are the only things that do.
 *
 * <p>The engine's own stdout/stderr never reach this loop raw: {@code RuleBase} already
 * captures them around every build (C-5), so whatever this class prints came through
 * {@link TextRenderer} or nowhere.
 */
final class InteractiveDriver {

    private final Shell shell;
    private final LineReader reader;
    private final PrintWriter out;
    private final TextRenderer.Options renderOptions;

    InteractiveDriver(Shell shell, LineReader reader, PrintWriter out, TextRenderer.Options renderOptions) {
        this.shell = shell;
        this.reader = reader;
        this.out = out;
        this.renderOptions = renderOptions;
    }

    int run() {
        while (true) {
            String prompt = shell.isPending() ? DrlShell.CONTINUATION_PROMPT : DrlShell.PROMPT;
            String line;
            try {
                line = reader.readLine(prompt);
            } catch (UserInterruptException e) {
                // Ctrl-C discards a pending snippet but never exits (US-02) — the same
                // outcome as typing /cancel, reported the same way, whether or not anything
                // was actually pending to discard.
                render(shell.execute("/cancel").orElse(null));
                continue;
            } catch (EndOfFileException e) {
                // Ctrl-D behaves as /exit (US-02).
                return 0;
            }

            String input = line.strip();
            if (input.isEmpty()) {
                continue;
            }
            if (input.equals("/exit")) {
                return 0;
            }

            render(shell.execute(input).orElse(null));
        }
    }

    private void render(@Nullable Outcome outcome) {
        if (outcome == null) {
            return;
        }
        TextRenderer.render(outcome, renderOptions).ifPresent(text -> {
            out.println(text);
            out.flush();
        });
    }
}
