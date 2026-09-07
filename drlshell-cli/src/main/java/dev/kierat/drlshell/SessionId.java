package dev.kierat.drlshell;

/**
 * A session's own identity within a {@link SessionRegistry}: a monotonic counter, minted once at
 * creation and never reused, never reassigned even after the session it named is closed
 * (`Q-19`'s `D-4`). Rendered {@code #N} - the sigil is free in this shell's grammar, unlike
 * {@code $} (the fact-id space) and {@code /} (a command).
 */
public record SessionId(long value) implements Comparable<SessionId> {

    public SessionId {
        if (value < 1) {
            throw new IllegalArgumentException("a session id is minted from 1, got " + value);
        }
    }

    @Override
    public int compareTo(SessionId other) {
        return Long.compare(value, other.value);
    }

    @Override
    public String toString() {
        return "#" + value;
    }
}
