package dev.kierat.drlshell;

import java.io.PrintWriter;
import java.util.List;
import java.util.Optional;

import org.jline.reader.EndOfFileException;
import org.jline.reader.History;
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
    private final boolean colorEnabled;
    private final boolean quiet;

    InteractiveDriver(Shell shell, LineReader reader, PrintWriter out, boolean colorEnabled, boolean quiet) {
        this.shell = shell;
        this.reader = reader;
        this.out = out;
        this.colorEnabled = colorEnabled;
        this.quiet = quiet;
    }

    int run() {
        // US-31 task T5: whatever History LineReaderBuilder was given — DrlShell binds a
        // DefaultHistory with its own automatic per-line recording disabled
        // (LineReader.DISABLE_HISTORY), so the only entries it ever holds are the ones
        // mirrored below, one per complete unit, never one per physical line.
        History jlineHistory = reader.getHistory();
        while (true) {
            String prompt = promptFor(shell);
            String line;
            try {
                line = reader.readLine(prompt);
            } catch (UserInterruptException e) {
                // Ctrl-C discards a pending snippet but never exits (US-02) — the same
                // outcome as typing /cancel, reported the same way, whether or not anything
                // was actually pending to discard.
                render(executeAndMirrorHistory("/cancel", jlineHistory));
                continue;
            } catch (EndOfFileException e) {
                // Ctrl-D behaves as /exit (US-02).
                return 0;
            }

            // US-32 milestone review: only stripped() here, for the /exit and blank-line
            // checks this class alone needs — Shell.execute is handed the raw line. Every
            // classification Shell performs already strips its own local copy before
            // matching (classifyFresh/continueBuffering/handleCommand), so passing the raw
            // line changes no classification; what it fixes is that a rule typed with
            // indented when/then clauses is no longer flush against the left margin by the
            // time /list <id> or /save reads it back (docs/tasks/M6/milestone-a-reproducible-
            // session.adoc's own <<m-content>>, "Is /list <id>'s 'verbatim' source verbatim?
            // No.") — US-30's own file-reading paths (OpenCommand, ScriptDriver) never had
            // this defect, since neither of them ever calls String.strip() on a line before
            // handing it to Shell.execute.
            String stripped = line.strip();
            if (stripped.isEmpty()) {
                continue;
            }
            if (stripped.equals("/exit")) {
                return 0;
            }

            render(executeAndMirrorHistory(line, jlineHistory));
        }
    }

    /**
     * US-33: "pending work is visible" (US-21's own deferred fragment). Computed fresh on every
     * loop iteration, exactly as the pending-snippet/continuation choice already is — no state
     * cached in this class. Satisfies the scenario's own two "When" clauses (typing {@code
     * /facts}, or pressing Enter on an empty line) the same way: both re-display this
     * already-updated prompt on their very next {@code readLine} call, so one ambient marker
     * covers both without a second, {@code /facts}-specific rendering path.
     */
    static String promptFor(Shell shell) {
        String base = shell.isPending() ? DrlShell.CONTINUATION_PROMPT : DrlShell.PROMPT;
        return shell.hasPendingWork() ? "*" + base : base;
    }

    /**
     * US-31 task T5: {@code Shell}'s own recording (task T3) is the single source of truth for
     * what counts as a complete unit — this mirrors whatever it just recorded into JLine's own
     * history, rather than re-deriving the decision here. Comparing sizes before/after, rather
     * than assuming every call adds exactly one entry, is deliberate: a continuation line mid
     * snippet adds nothing, and this method must not add an empty or stale entry for it.
     *
     * <p>Mirrors only when {@code jlineHistory} is a {@link SessionHistory} — the type {@code
     * DrlShell} always binds in production. A plain {@code History} (what a caller gets if
     * it never called {@code LineReaderBuilder.history(...)} at all, as {@code
     * InteractiveDriverTest}'s own first test still does) is left alone rather than mirrored
     * into via the ordinary {@code add(String)}, which — unlike {@code SessionHistory.record}
     * — would still be receiving one call per physical line, the exact granularity this task
     * exists to fix.
     */
    private @Nullable Outcome executeAndMirrorHistory(String line, History jlineHistory) {
        int before = shell.historyEntries().size();
        Optional<Outcome> result = shell.execute(line);
        List<HistoryStore.Entry> after = shell.historyEntries();
        if (after.size() > before && jlineHistory instanceof SessionHistory sessionHistory) {
            sessionHistory.record(after.getLast().text());
        }
        return result.orElse(null);
    }

    private void render(@Nullable Outcome outcome) {
        if (outcome == null) {
            return;
        }
        // Built fresh on every line (US-11a), never cached: table.max-width is read through
        // Shell.tableMaxWidth() so a /set typed mid-session reaches the very next line
        // rendered, the same "read through, never capture" discipline D-22 established for
        // RuleBase, applied here to a value instead of an object.
        TextRenderer.Options renderOptions = new TextRenderer.Options(colorEnabled, quiet, shell.tableMaxWidth());
        TextRenderer.render(outcome, renderOptions).ifPresent(text -> {
            out.println(text);
            out.flush();
        });
    }
}
