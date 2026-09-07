package dev.kierat.drlshell;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Every complete input unit the session has seen, in order, with a 1-based sequence number -
 * a single command line, or a whole multi-line snippet joined with real newlines, never one
 * entry per physical line. Owned by {@link Shell}, the same way {@code SnippetStore} is, and
 * deliberately carries no dependency on JLine or any terminal type ({@code Shell} must not
 * know a terminal exists) - {@code InteractiveDriver} mirrors this store's own entries into a
 * bound {@code org.jline.reader.History} separately, for Up/Down and Ctrl-R recall, rather
 * than this class reaching for one itself.
 *
 * <p>What decides whether a unit is worth recording lives in {@link Shell#execute}, not here:
 * this class only ever appends what it is told to, in the order it is told, exactly
 * {@code SnippetStore}'s own "store, do not decide" split between itself and the commands
 * that call it.
 */
public final class HistoryStore {

    private final List<String> entries = new ArrayList<>();

    /** Appends one complete unit - the next sequence number is always {@code entries().size()}. */
    void record(String text) {
        entries.add(text);
    }

    /**
     * Replaces the most recently recorded entry's own text - {@code SessionRouter}'s own
     * compensation for stripping {@code --session <id|alias>} before forwarding to {@code
     * Shell.execute} (the deviation {@code CLAUDE.md}'s input-layer rule names): {@code Shell}
     * records the stripped line it was actually handed, and this restores what the author
     * actually typed, so a later {@code /!} replays to the session originally named even after
     * the current target has moved on. A no-op against an empty store - nothing was recorded to
     * replace.
     */
    void replaceLastText(String text) {
        if (!entries.isEmpty()) {
            entries.set(entries.size() - 1, text);
        }
    }

    /** Every recorded entry, 1-based, in recording order. */
    public List<Entry> entries() {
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
    public record Entry(int sequenceNumber, String text) {}
}
