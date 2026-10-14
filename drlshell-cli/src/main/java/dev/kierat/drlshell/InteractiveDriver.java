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

import dev.kierat.drlshell.render.OutcomeRenderer;
import dev.kierat.drlshell.render.TextRenderer;

/**
 * The interactive read-eval-print loop: reads one line through JLine, hands it to
 * {@link SessionRouter#execute}, renders the {@link Outcome} it returns. Nothing below
 * {@code Shell.execute} knows a terminal exists - this class, and {@code DrlShell} which owns
 * the {@code Terminal} and {@code LineReader} this class is handed, are the only things that do.
 *
 * <p><b>Driven through a {@link SessionRouter}, not a bare {@link Shell}</b> ({@code T-10}) -
 * the same seam {@link ScriptDriver} already had, so {@code /session} and {@code --session} work
 * typed at the prompt exactly as they do in a script. <b>No {@link Shell} is ever held in a
 * field:</b> every read resolves the current session fresh, because {@code /session} moves the
 * target between two iterations of the loop and {@code /session close} releases the rule base of
 * the session it names ({@code C-21}) - a captured reference would go on addressing a closed
 * {@code KieSession}. That applies to the prompt, the renderer's own settings supplier, the
 * history mirror and {@link #interrupt()} alike.
 *
 * <p>A {@code /session} line is answered by the router and never reaches {@code Shell.execute},
 * so - like every other command the router handles itself - it is not recorded in
 * {@code HistoryStore} and therefore not mirrored into JLine's own history either. That is
 * {@code ScriptDriver}'s behaviour too, and changing it would be new behaviour needing its own
 * story ({@code P-1}).
 *
 * <p>The engine's own stdout/stderr never reach this loop raw: {@code RuleBase} already captures
 * them around every build, so whatever this class prints came through the
 * {@link OutcomeRenderer} {@code --format} selected, or nowhere.
 *
 * <h2>Interrupting a runaway {@code /fire}</h2>
 *
 * {@code Terminal.handle(Signal.INT, handler)} is registered once, in {@link #run()}, before the
 * read loop begins - never re-registered per iteration. {@code readLine()} itself saves whatever
 * handler is installed when it starts, installs its own (which turns Ctrl-C into
 * {@link UserInterruptException} for the blocking read), and restores the saved one in a
 * {@code finally} block that runs regardless of how the read ended. So this class's own handler
 * is active for exactly the window {@code readLine()} is not - precisely the window
 * {@link Shell#execute} runs in, {@code /fire} included - and the existing Ctrl-C-cancels-a-
 * pending-snippet behavior, which depends on {@code readLine()}'s own handler, is untouched.
 *
 * <p>The handler calls {@code shell.haltFiring()} unconditionally. Halting a session with
 * nothing in progress does not linger into a later, unrelated fire, and halting one from another
 * thread while {@code fireAllRules()} blocks makes it return normally with the real partial
 * count, never throw. {@link #interruptedDuringFire} is this class's own bookkeeping, not the
 * engine's: it is reset before every unit and checked after, and the returned {@link Outcome} is
 * wrapped in {@link Outcome.FireInterrupted} only when both the flag is set <em>and</em> the
 * outcome is one {@code /fire} actually produces - a stray Ctrl-C landing in the vanishing
 * window around some other, near-instantaneous command harmlessly halts nothing and wraps
 * nothing.
 *
 * <p><b>{@link #interrupt()} is a package-private seam, not merely the registered handler's own
 * inline lambda body.</b> A genuine OS-delivered Ctrl-C, and a fake, streams-backed
 * {@code Terminal} calling {@code raise(Signal.INT)} from an arbitrary thread while a real,
 * CPU-bound {@code fireAllRules()} blocks another, are not the same claim - driving that
 * combination through a fake terminal hangs the read loop's own next {@code readLine()} call for
 * reasons internal to the fake terminal, not to this class's own logic. Tests therefore call
 * {@link #interrupt()} directly, substituting at the API boundary a test harness cannot reach -
 * the same technique used for a keypress ({@code ShellCompleter}'s own Tab-completion tests) and
 * for prompt text ({@link #promptFor}) - proving this class's own halt-and-wrap logic against a
 * real, blocking {@code KieSession}, while leaving "does a real terminal's signal delivery reach
 * {@code Terminal.handle}'s registered callback" to a narrower, isolated check of that mechanism
 * alone.
 */
final class InteractiveDriver {

    private final SessionRouter router;
    private final LineReader reader;
    private final PrintWriter out;
    private final OutcomeRenderer renderer;
    private final AtomicBoolean interruptedDuringFire = new AtomicBoolean(false);

    InteractiveDriver(SessionRouter router, LineReader reader, PrintWriter out, boolean colorEnabled,
            boolean quiet) {
        this(router, reader, out, colorEnabled, quiet, OutputFormat.TEXT);
    }

    /** {@code format} defaults to {@link OutputFormat#TEXT} above - every pre-existing call
     * site, production and test, keeps meaning exactly what it always meant. */
    InteractiveDriver(SessionRouter router, LineReader reader, PrintWriter out, boolean colorEnabled, boolean quiet,
            OutputFormat format) {
        this.router = router;
        this.reader = reader;
        this.out = out;
        // A Supplier, called per rendered line rather than an Options frozen here:
        // table.max-width and fire.stack-trace are read through Shell so a /set typed
        // mid-session reaches the very next line rendered. Both are shell-wide (T-1), so
        // which session currentShell() answers with never changes what they say - it is read
        // through rather than captured for the reason every other collaborator here is: a
        // captured Shell would outlive a /session close of the session it named (C-21).
        this.renderer = format.renderer(() -> new TextRenderer.Options(colorEnabled, quiet,
                currentShell().tableMaxWidth(), currentShell().stackTraceOnRequest()));
    }

    int run() {
        // Registered once, before the loop starts - see the class Javadoc's own "interrupting a
        // runaway /fire" section for why this and readLine()'s own handler never conflict.
        reader.getTerminal().handle(Terminal.Signal.INT, signal -> interrupt());

        // Whatever history the reader was built with. The session history bound there swallows
        // JLine's own automatic per-line recording outright, so the only entries it holds are the
        // ones mirrored below - one per complete unit, never one per physical line.
        History jlineHistory = reader.getHistory();
        while (true) {
            String prompt = prompt();
            String line;
            try {
                line = reader.readLine(prompt);
            } catch (UserInterruptException e) {
                // Ctrl-C discards a pending snippet but never exits - the same outcome as
                // typing /cancel, reported the same way, whether or not anything was actually
                // pending to discard.
                render(executeAndMirrorHistory("/cancel", jlineHistory));
                continue;
            } catch (EndOfFileException e) {
                // Ctrl-D behaves as /exit.
                return 0;
            }

            // Only stripped() here, for the /exit and blank-line checks this class alone
            // needs - Shell.execute is handed the raw line. Every classification Shell performs
            // already strips its own local copy before matching (classifyFresh/
            // continueBuffering/handleCommand), so passing the raw line changes no
            // classification; what it fixes is that a rule typed with indented when/then
            // clauses is no longer flush against the left margin by the time /list <id> or
            // /save reads it back. OpenCommand's and ScriptDriver's own file-reading paths never
            // had this defect, since neither of them ever calls String.strip() on a line before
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
     * Exactly what {@link #run()} passes to {@code readLine} - package-private so a test can
     * assert on prompt text a dumb {@link Terminal} never echoes (it substitutes its own fixed
     * placeholder), the same substitution {@link #promptFor} itself already stands for.
     */
    String prompt() {
        return promptFor(currentShell(), targetLabel(router.registry()));
    }

    /**
     * {@code Q-19}'s {@code D-5}: the name of the session commands are addressed at, present
     * only while more than one is live - an alias if the target has one, its rendered id
     * ({@code #2}) if it does not. A single-session shell names nothing, which is what keeps its
     * prompt byte-identical to {@code 1.1.0}'s.
     */
    static Optional<String> targetLabel(SessionRegistry registry) {
        if (registry.size() < 2) {
            return Optional.empty();
        }
        SessionId current = registry.current();
        return Optional.of(registry.aliasOf(current).orElseGet(current::toString));
    }

    /**
     * Whichever session is current <em>at this moment</em> - never cached in a field. A
     * {@code /session} switch moves it between two iterations of {@link #run()}'s own loop, and
     * a {@code /session close} releases the rule base of the session it names ({@code C-21}), so
     * a captured reference would address a closed session's own {@code KieSession}.
     */
    private Shell currentShell() {
        return router.registry().currentShell();
    }

    /**
     * The exact logic {@code Terminal.Signal.INT} invokes - package-private so a test can call
     * it directly, bypassing JLine's own signal-delivery machinery entirely, the same
     * "substitute at the API boundary the real keypress/signal cannot reach in a test harness"
     * technique {@code ShellCompleter}'s own Tab-completion tests and {@link #promptFor} already
     * use for this class. {@code shell.haltFiring()} resolves the live session fresh underneath,
     * never captured, the same read-through discipline every other cross-call collaborator uses.
     */
    void interrupt() {
        interruptedDuringFire.set(true);
        currentShell().haltFiring();
    }

    /**
     * Marks whether pending work exists, so it is visible in the prompt. Computed fresh on
     * every loop iteration, exactly as the pending-snippet/continuation choice already is - no
     * state cached in this class. Typing {@code /facts} or pressing Enter on an empty line both
     * re-display this already-updated prompt on their very next {@code readLine} call, so one
     * ambient marker covers both without a second, {@code /facts}-specific rendering path.
     *
     * <p>Sugar for {@link #promptFor(Shell, Optional)} with no target named - a single-session
     * shell's own prompt, byte-identical to {@code 1.1.0}'s, and every existing call site's own
     * meaning.
     */
    static String promptFor(Shell shell) {
        return promptFor(shell, Optional.empty());
    }

    /**
     * {@code Q-19}'s {@code D-5}: the prompt names the session commands are addressed at, but
     * only when more than one is live - {@code sessionLabel} is that name (an alias, or a
     * rendered id when the session has none), empty exactly when a single session means there is
     * no choice to name. {@code drl> } becomes {@code drl(api)> }; the continuation form
     * widens to match, right-aligned the same way {@code DrlShell.CONTINUATION_PROMPT} already
     * is against {@code DrlShell.PROMPT} - computed here rather than as a second constant per
     * possible label, since a label's own width varies. The {@code *} pending-work marker stays
     * exactly where it was: prefixed onto whichever of the two the pending-snippet check chose.
     */
    static String promptFor(Shell shell, Optional<String> sessionLabel) {
        String prompt = sessionLabel.map(label -> "drl(" + label + ")> ").orElse(DrlShell.PROMPT);
        String base = shell.isPending() ? continuationFor(prompt) : prompt;
        return shell.hasPendingWork() ? "*" + base : base;
    }

    /**
     * Right-aligns {@code "...> "} to {@code prompt}'s own width - for the unnamed, single-session
     * prompt this reproduces {@code DrlShell.CONTINUATION_PROMPT} exactly, since {@code
     * "drl> "} and {@code "...> "} are both 5 characters wide.
     */
    private static String continuationFor(String prompt) {
        String ellipsis = "...> ";
        int padding = Math.max(0, prompt.length() - ellipsis.length());
        return " ".repeat(padding) + ellipsis;
    }

    /**
     * {@code Shell}'s own recording is the single source of truth for what counts as a complete
     * unit - this mirrors whatever it just recorded into JLine's own history, rather than
     * re-deriving the decision here. Comparing sizes before/after, rather than assuming every
     * call adds exactly one entry, is deliberate: a continuation line mid snippet adds nothing,
     * and this method must not add an empty or stale entry for it.
     *
     * <p>Mirrors only when {@code jlineHistory} is a {@link SessionHistory} - the type {@code
     * DrlShell} always binds in production. A plain {@code History} (what a caller gets if it
     * never called {@code LineReaderBuilder.history(...)} at all) is left alone rather than
     * mirrored into via the ordinary {@code add(String)}, which - unlike
     * {@code SessionHistory.record} - would still be receiving one call per physical line, the
     * exact granularity this method exists to avoid.
     */
    private @Nullable Outcome executeAndMirrorHistory(String line, History jlineHistory) {
        // Through the router, never straight to a Shell: /session is handled above
        // Shell.execute entirely (Q-19's D-1), and --session addresses a line at a session
        // other than the current one. HistoryStore is shell-wide (T-1), so the before/after
        // comparison below reads the same store whichever session answered - including a line
        // the router forwarded elsewhere, whose recorded text it has already replaced with what
        // was actually typed, address and all.
        int before = currentShell().historyEntries().size();
        Optional<Outcome> result = router.execute(line);
        // The index learns a classpath change on the line that made it, not on the next Tab (US-38).
        if (currentShell().hasLocalContent()) {
            TypeNameIndex.shared().track(currentShell().classpathEntries());
        }
        List<HistoryStore.Entry> after = currentShell().historyEntries();
        if (after.size() > before && jlineHistory instanceof SessionHistory sessionHistory) {
            sessionHistory.record(after.getLast().text());
        }
        return result.orElse(null);
    }

    /**
     * Whether {@code outcome} is one {@code /fire}/{@code /fire --agenda-group} itself
     * produces - the only shapes {@link Outcome.FireInterrupted} may ever wrap. Checked
     * structurally, never by inspecting the line that was typed: a stray Ctrl-C landing during
     * some other, near-instantaneous command sets {@link #interruptedDuringFire} too, and
     * {@code shell.haltFiring()} on a session with nothing in progress is harmless (see the
     * class Javadoc) - this check is what keeps that harmless halt from also producing a
     * misleading "Interrupted" wrapper around an unrelated outcome.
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
        renderer.render(outcome).ifPresent(text -> {
            out.println(text);
            out.flush();
        });
    }
}
