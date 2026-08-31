package dev.kierat.drlshell;

import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * {@code /history [--rerun <n>]} (US-31): lists every complete input unit the session has
 * recorded, or replays one by its sequence number — the long spelling of {@link BangCommand},
 * both funnelled through {@link HistoryReplay} so the two can never drift apart.
 *
 * <p>Takes {@code Shell::historyEntries}/{@code Shell::execute} as function references, not a
 * {@link Shell} — the same narrow-interface discipline {@link OpenCommand} already follows
 * (D-8), bound in {@code Shell}'s own constructor.
 */
final class HistoryCommand implements ShellCommand {

    private final Supplier<List<HistoryStore.Entry>> historyEntries;
    private final Function<String, Optional<Outcome>> executor;

    HistoryCommand(Supplier<List<HistoryStore.Entry>> historyEntries, Function<String, Optional<Outcome>> executor) {
        this.historyEntries = historyEntries;
        this.executor = executor;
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
            return HistoryReplay.replay(trimmed.substring("--rerun".length()).strip(), historyEntries, executor);
        }
        return new Outcome.NoOp("/history takes no argument, or --rerun <n>");
    }

    private Outcome list() {
        List<Outcome.HistoryRow> rows = historyEntries.get().stream()
                .map(entry -> new Outcome.HistoryRow(entry.sequenceNumber(), headline(entry.text())))
                .toList();
        return new Outcome.HistoryListed(rows);
    }

    /** The entry's own first line — {@code /list}'s own "brief by default" split, applied here. */
    private static String headline(String text) {
        return text.lines().findFirst().orElse("");
    }
}
