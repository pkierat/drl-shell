package dev.kierat.drlshell;

import java.time.Instant;

import org.jline.reader.impl.history.DefaultHistory;

/**
 * US-31 task T5: a {@code DefaultHistory} whose own automatic per-{@code readLine} recording is
 * swallowed — {@code LineReaderImpl} calls {@link #add(Instant, String)} once every time a line
 * is accepted, which would record a five-line {@code rule} block as five separate entries.
 * {@link #record(String)} is the only path that actually reaches the real, inherited
 * implementation, called by {@code InteractiveDriver} once per complete unit, mirroring {@code
 * Shell}'s own recording (task T3) rather than JLine's per-line default.
 *
 * <p><b>Measured, not assumed (`docs/tasks/M7/us-31.adoc`'s own probe):</b> {@code
 * LineReader.DISABLE_HISTORY} looked like the simpler fix, but does not merely suppress the
 * automatic call — against a real, driven {@code LineReader}, it silently blocks *every*
 * {@code History.add} call made after the first {@code readLine()}, including ones made through
 * this exact override chain, so a caller-invoked add after any reading has occurred is a silent
 * no-op under that variable. Overriding {@link #add(Instant, String)} directly, with a second,
 * non-interface method reaching {@code super.add(...)} explicitly, is unaffected by whatever
 * internal state {@code DISABLE_HISTORY} touches, and was verified to keep working across
 * repeated {@code readLine()} calls.
 */
final class SessionHistory extends DefaultHistory {

    @Override
    public void add(Instant time, String line) {
        // JLine's own automatic per-accept call lands here and is discarded — every real
        // entry arrives through record(String) instead.
    }

    /** The one path that reaches the real, inherited history — one call per complete unit. */
    void record(String text) {
        super.add(Instant.now(), text);
    }
}
