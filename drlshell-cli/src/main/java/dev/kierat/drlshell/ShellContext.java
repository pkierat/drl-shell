package dev.kierat.drlshell;

import java.util.Optional;

import org.jspecify.annotations.Nullable;

/**
 * State that belongs to the shell, not to any one session: command history, {@code /set}'s own
 * settings, the editor invoker {@code DrlShell.runInteractive} wires up once a real terminal
 * exists, and whether confirmations are disabled. {@code Q-19}'s own measurement is what put
 * these four fields here and no others - {@code table.max-width} and {@code fire.stack-trace}
 * are rendering concerns, {@code package} is read by exactly one consumer, history is "the
 * shell's own memory of what was typed", and an editor invoker is a terminal the whole process
 * shares, not a per-session resource. None of it is rule-base state: a {@link Shell} never
 * touches it from {@code replaceRuleBase}/{@code resetSession}, which is what already let a
 * setting survive {@code /reset} before this class existed - moving the fields here changes
 * where they live, not that discipline.
 *
 * <p>{@code new Shell()} builds its own {@code ShellContext}, so a single-session shell is
 * unaffected. A caller that hands several {@link Shell}s the same instance - {@code
 * SessionRegistry}, {@code US-55} - is what makes the state shell-wide rather than per session:
 * one history, one set of settings, one editor invoker, one confirmations flag, no matter how
 * many sessions are live.
 */
public final class ShellContext {

    private final HistoryStore historyStore = new HistoryStore();
    private final Settings settings = new Settings();
    private @Nullable EditorInvoker editorInvoker = null;
    private boolean confirmationsDisabled = false;

    public HistoryStore historyStore() {
        return historyStore;
    }

    public Settings settings() {
        return settings;
    }

    public Optional<EditorInvoker> editorInvoker() {
        return Optional.ofNullable(editorInvoker);
    }

    void enableInteractiveEditing(EditorInvoker invoker) {
        this.editorInvoker = invoker;
    }

    boolean confirmationsDisabled() {
        return confirmationsDisabled;
    }

    void disableConfirmations() {
        confirmationsDisabled = true;
    }

    void enableConfirmations() {
        confirmationsDisabled = false;
    }
}
