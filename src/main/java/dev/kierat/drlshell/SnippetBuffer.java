package dev.kierat.drlshell;

import dev.kierat.drlshell.definitions.SnippetKind;

/**
 * Accumulates a multi-line snippet across several {@link Shell#execute} calls — the US-12
 * subset task T8 cannot ship without: whether a snippet is pending, so {@code Shell} can
 * switch how it treats the next line, and {@code /cancel}'s discard.
 *
 * <p>A single {@code execute} call that already holds a complete snippet never touches this
 * class: {@code Shell} only starts buffering once {@link InputClassifier} reports the text
 * incomplete, and both paths converge on the same submission code once a snippet is complete
 * either way.
 */
final class SnippetBuffer {

    private StringBuilder text;
    private SnippetKind kind;

    boolean isPending() {
        return text != null;
    }

    SnippetKind kind() {
        return kind;
    }

    String contents() {
        return text.toString();
    }

    void start(SnippetKind kind, String firstLine) {
        this.kind = kind;
        this.text = new StringBuilder(firstLine);
    }

    void append(String line) {
        text.append('\n').append(line);
    }

    /** Cannot fail to clear the buffer — there is no state here it could fail to reach. */
    void clear() {
        text = null;
        kind = null;
    }
}
