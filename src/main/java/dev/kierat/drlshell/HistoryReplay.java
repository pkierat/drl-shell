package dev.kierat.drlshell;

import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * US-31: the "resolve a sequence number, replay its text as if typed" logic both
 * {@code /history --rerun <n>} and {@code /! <n>} reach — one implementation, so the two
 * spellings can never drift apart in behaviour.
 */
final class HistoryReplay {

    private HistoryReplay() {
    }

    static Outcome replay(String rawSequenceNumber, Supplier<List<HistoryStore.Entry>> historyEntries,
            Function<String, Optional<Outcome>> executor) {
        Optional<Integer> sequenceNumber = parse(rawSequenceNumber);
        if (sequenceNumber.isEmpty()) {
            return new Outcome.NoOp("'" + rawSequenceNumber
                    + "' is not a valid history sequence number — expected a positive integer");
        }
        Optional<String> text = historyEntries.get().stream()
                .filter(entry -> entry.sequenceNumber() == sequenceNumber.get())
                .map(HistoryStore.Entry::text)
                .findFirst();
        if (text.isEmpty()) {
            return new Outcome.NoOp("no history entry " + sequenceNumber.get());
        }
        // "As if typed" (US-31's own wording): Shell.execute is the identical entry point a
        // driver calls, so the replayed text is recorded as its own new entry too, exactly as
        // retyping it would be — no special-casing here, Shell.execute's own recording (task
        // T3) is the single source of truth for what counts as a complete unit.
        return executor.apply(text.get())
                .orElseGet(() -> new Outcome.NoOp("history entry " + sequenceNumber.get() + " produced no result"));
    }

    private static Optional<Integer> parse(String text) {
        try {
            int value = Integer.parseInt(text);
            return value >= 1 ? Optional.of(value) : Optional.empty();
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }
}
