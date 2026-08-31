package dev.kierat.drlshell;

import java.io.PrintWriter;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

import org.jline.reader.EndOfFileException;
import org.jline.reader.History;
import org.jline.reader.LineReader;
import org.jline.reader.UserInterruptException;
import org.jline.terminal.Terminal;
import org.jspecify.annotations.Nullable;

import dev.kierat.drlshell.render.JsonRenderer;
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
 * {@link TextRenderer}/{@link JsonRenderer} or nowhere.
 *
 * <h2>US-21: interrupting a runaway {@code /fire}</h2>
 *
 * {@code Terminal.handle(Signal.INT, handler)} is registered once, in {@link #run()}, before
 * the read loop begins — never re-registered per iteration. Measured directly, reading
 * {@code LineReaderImpl}'s own source before trusting it (P-3): {@code readLine()} itself
 * saves whatever handler is installed when it starts, installs its own (which turns Ctrl-C
 * into {@link UserInterruptException} for the blocking read), and restores the saved one in a
 * {@code finally} block that runs regardless of how the read ended. So this class's own
 * handler is active for exactly the window {@code readLine()} is not — precisely the window
 * {@link Shell#execute} runs in, {@code /fire} included — and US-02's own Ctrl-C-cancels-a-
 * pending-snippet behaviour, which depends on {@code readLine()}'s own handler, is untouched.
 *
 * <p>The handler calls {@code shell.session().halt()} unconditionally — measured directly
 * against a real {@code KieSession} that halting one with nothing in progress does not linger
 * into a later, unrelated fire, and that halting one from another thread while
 * {@code fireAllRules()} blocks makes it return normally with the real partial count, never
 * throw. {@link #interruptedDuringFire} is this class's own bookkeeping, not the engine's: it
 * is reset before every unit and checked after, and the returned {@link Outcome} is wrapped in
 * {@link Outcome.FireInterrupted} only when both the flag is set <em>and</em> the outcome is
 * one {@code /fire} actually produces — a stray Ctrl-C landing in the vanishing window around
 * some other, near-instantaneous command harmlessly halts nothing and wraps nothing.
 *
 * <p><b>{@link #interrupt()} is a package-private seam, not merely the registered handler's own
 * inline lambda body.</b> A genuine OS-delivered Ctrl-C, and this project's own test harness's
 * fake, streams-backed {@code Terminal} calling {@code raise(Signal.INT)} from an arbitrary
 * thread while a real, CPU-bound {@code fireAllRules()} blocks another, are not the same claim
 * — measured directly, driving that combination hung the read loop's own next {@code
 * readLine()} call for reasons internal to the fake terminal, not to this class's own logic.
 * {@code InteractiveDriverTest} therefore calls {@link #interrupt()} directly, the same
 * "substitute at the API boundary a test harness cannot reach" discipline already established
 * for a keypress ({@code ShellCompleter}'s own Tab-completion tests) and for prompt text
 * ({@link #promptFor}) — proving this class's own halt-and-wrap logic against a real, blocking
 * {@code KieSession}, while leaving "does a real terminal's signal delivery reach {@code
 * Terminal.handle}'s registered callback" to a narrower, isolated check of that mechanism alone.
 */
final class InteractiveDriver {

    private final Shell shell;
    private final LineReader reader;
    private final PrintWriter out;
    private final boolean colorEnabled;
    private final boolean quiet;
    private final OutputFormat format;
    private final AtomicBoolean interruptedDuringFire = new AtomicBoolean(false);

    InteractiveDriver(Shell shell, LineReader reader, PrintWriter out, boolean colorEnabled, boolean quiet) {
        this(shell, reader, out, colorEnabled, quiet, OutputFormat.TEXT);
    }

    /** US-35a: {@code format} defaults to {@link OutputFormat#TEXT} above — every pre-existing
     * call site, production and test, keeps meaning exactly what it always meant (P-11). */
    InteractiveDriver(Shell shell, LineReader reader, PrintWriter out, boolean colorEnabled, boolean quiet,
            OutputFormat format) {
        this.shell = shell;
        this.reader = reader;
        this.out = out;
        this.colorEnabled = colorEnabled;
        this.quiet = quiet;
        this.format = format;
    }

    int run() {
        // US-21: registered once, before the loop starts — see the class Javadoc's own
        // "interrupting a runaway /fire" section for why this and readLine()'s own handler
        // never conflict.
        reader.getTerminal().handle(Terminal.Signal.INT, signal -> interrupt());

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

            interruptedDuringFire.set(false);
            Outcome outcome = executeAndMirrorHistory(line, jlineHistory);
            if (interruptedDuringFire.get() && isFireShaped(outcome)) {
                outcome = new Outcome.FireInterrupted(outcome);
            }
            render(outcome);
        }
    }

    /**
     * US-21: the exact logic {@code Terminal.Signal.INT} invokes — package-private so a test
     * can call it directly, bypassing JLine's own signal-delivery machinery entirely, the same
     * "substitute at the API boundary the real keypress/signal cannot reach in a test harness"
     * discipline {@code ShellCompleter}'s own Tab-completion tests and {@link #promptFor}
     * already established for this class. {@code shell.session()} is read fresh, never
     * captured, the same D-22 discipline every other cross-call collaborator reads through.
     */
    void interrupt() {
        interruptedDuringFire.set(true);
        shell.session().halt();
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

    /**
     * US-21: whether {@code outcome} is one {@code /fire}/{@code /fire --agenda-group} itself
     * produces — the only shapes {@link Outcome.FireInterrupted} may ever wrap. Checked
     * structurally, never by inspecting the line that was typed: a stray Ctrl-C landing during
     * some other, near-instantaneous command sets {@link #interruptedDuringFire} too, and
     * {@code shell.session().halt()} on a session with nothing in progress is already measured
     * harmless (the class Javadoc's own reasoning) — this check is what keeps that harmless
     * halt from also producing a misleading "Interrupted" wrapper around an unrelated outcome.
     */
    private static boolean isFireShaped(@Nullable Outcome outcome) {
        return outcome instanceof Outcome.RulesFired
                || outcome instanceof Outcome.FireFailed
                || outcome instanceof Outcome.AgendaGroupFired
                || outcome instanceof Outcome.AgendaGroupFireFailed;
    }

    private void render(@Nullable Outcome outcome) {
        if (outcome == null) {
            return;
        }
        if (format == OutputFormat.JSON) {
            // US-35a: JSON is never suppressed by --quiet (a downstream consumer wants one
            // object per line, deterministically) and carries no colour — JsonRenderer's own
            // class Javadoc states the boundary this envelope draws.
            out.println(JsonRenderer.render(outcome));
            out.flush();
            return;
        }
        // Built fresh on every line (US-11a), never cached: table.max-width is read through
        // Shell.tableMaxWidth() so a /set typed mid-session reaches the very next line
        // rendered, the same "read through, never capture" discipline D-22 established for
        // RuleBase, applied here to a value instead of an object.
        TextRenderer.Options renderOptions = new TextRenderer.Options(
                colorEnabled, quiet, shell.tableMaxWidth(), shell.stackTraceOnRequest());
        TextRenderer.render(outcome, renderOptions).ifPresent(text -> {
            out.println(text);
            out.flush();
        });
    }
}
