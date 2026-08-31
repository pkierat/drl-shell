package dev.kierat.drlshell;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * US-31: every complete input unit the session has seen, in order, with a 1-based sequence
 * number — a single command line, or a whole multi-line snippet joined with real newlines,
 * never one entry per physical line. Owned by {@link Shell}, the same way {@code SnippetStore}
 * is (D-19), and deliberately carries no dependency on JLine or any terminal type (D-7:
 * {@code Shell} must not know a terminal exists) — {@code InteractiveDriver} mirrors this
 * store's own entries into a bound {@code org.jline.reader.History} separately, for Up/Down and
 * Ctrl-R recall, rather than this class reaching for one itself.
 *
 * <p>What decides whether a unit is worth recording lives in {@link Shell#execute} (US-31 task
 * T3), not here: this class only ever appends what it is told to, in the order it is told,
 * exactly {@code SnippetStore}'s own "store, do not decide" split between itself and the
 * commands that call it.
 */
final class HistoryStore {

    private final List<String> entries = new ArrayList<>();

    /** Appends one complete unit — the next sequence number is always {@code entries().size()}. */
    void record(String text) {
        entries.add(text);
    }

    /** Every recorded entry, 1-based, in recording order. */
    List<Entry> entries() {
        List<Entry> result = new ArrayList<>(entries.size());
        for (int i = 0; i < entries.size(); i++) {
            result.add(new Entry(i + 1, entries.get(i)));
        }
        return result;
    }

    /** The entry at {@code sequenceNumber} (1-based), or empty if out of range. */
    Optional<String> get(int sequenceNumber) {
        if (sequenceNumber < 1 || sequenceNumber > entries.size()) {
            return Optional.empty();
        }
        return Optional.of(entries.get(sequenceNumber - 1));
    }

    /** One recorded unit: its 1-based position and its own verbatim text. */
    record Entry(int sequenceNumber, String text) {}
}
