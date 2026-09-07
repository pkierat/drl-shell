package dev.kierat.drlshell.command;

import java.util.List;
import java.util.function.Supplier;

import dev.kierat.drlshell.HistoryReplay;
import dev.kierat.drlshell.HistoryStore;
import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.Shell;

/**
 * {@code /history [--rerun <n>]}: lists every complete input unit the session has recorded, or
 * replays one by its sequence number. The long spelling of {@link BangCommand}; both go through
 * one shared replay so the two cannot drift apart.
 */
final class HistoryCommand implements ShellCommand {

    private final Shell shell;
    private final Supplier<List<HistoryStore.Entry>> historyEntries;

    HistoryCommand(Shell shell) {
        this.shell = shell;
        this.historyEntries = shell::historyEntries;
    }

    @Override
    public String name() {
        return "history";
    }

    @Override
    public String syntax() {
        return "/history [--rerun <n>]";
    }

    @Override
    public String help() {
        return "List every input line of the session, or replay one by its sequence number.";
    }

    @Override
    public String topic() {
        return "Introspection and Persistence";
    }

    @Override
    public String example() {
        return "/history --rerun 12";
    }

    @Override
    public Outcome execute(String arguments) {
        String trimmed = arguments.strip();
        if (trimmed.isEmpty()) {
            return list();
        }
        if (trimmed.startsWith("--rerun")) {
            return HistoryReplay.replay(trimmed.substring("--rerun".length()).strip(), historyEntries,
                    shell.replayExecutor());
        }
        return new Outcome.NoOp("/history takes no argument, or --rerun <n>");
    }

    private Outcome list() {
        List<Outcome.HistoryRow> rows = historyEntries.get().stream()
                .map(entry -> new Outcome.HistoryRow(entry.sequenceNumber(), headline(entry.text())))
                .toList();
        return new Outcome.HistoryListed(rows);
    }

    /** The entry's first line - the same "brief by default" split {@code /list} uses. */
    private static String headline(String text) {
        return text.lines().findFirst().orElse("");
    }

    /** {@code Q-19}'s {@code D-3}: history is shell-wide, not per session. */
    @Override
    public Scope scope() {
        return Scope.SHELL;
    }
}
