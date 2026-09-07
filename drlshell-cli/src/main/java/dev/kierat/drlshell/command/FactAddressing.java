package dev.kierat.drlshell.command;

import java.util.List;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.PatternAddress;

/**
 * What every command that addresses a fact by pattern has to answer when a pattern resolves to
 * nothing, to too much, or to something the compiler refused.
 *
 * <p>{@code /delete} and {@code /update} each carried private, identical copies of all of this,
 * down to the "use --all to act on all of them" text built twice. {@code /facts} shares the
 * {@link #invalid} arm and, deliberately, none of the others: a read-only listing answers with an
 * empty listing rather than a warning, and cannot be ambiguous at all.
 *
 * <p><b>Not on {@link PatternAddress}</b>, which never touches {@link Outcome} - the wording a
 * caller gives an invalid resolution is that caller's own choice. That boundary stands; this is
 * the callers agreeing among themselves on their own side of it. It is also why each command
 * still writes its own exhaustive {@code switch} over the four resolutions rather than handing
 * the whole decision away: the arm that says what the command actually does stays where it can
 * be read beside the refusals it shares.
 *
 * <p><b>The liveness check this class once shared (M16's own T-8) is gone, not moved.</b> {@code
 * /delete} and {@code /update} both now resolve a handle through {@link
 * dev.kierat.drlshell.spi.Engine#fact}/{@code update}, which already answers
 * "unknown or has been retracted" for a stale entry itself - the same check, performed once,
 * below the boundary that used to make every caller above it repeat it.
 */
final class FactAddressing {

    private FactAddressing() {
    }

    /** {@code Resolution.NoMatches} for a mutating command: a warning shape, nothing to act on. */
    static Outcome noMatches(String pattern) {
        return new Outcome.NoOp("'" + pattern + "' matches 0 facts");
    }

    /**
     * {@code Resolution.Ambiguous}: more than one fact matched and {@code --all} was not given,
     * so nothing is acted on and every candidate is named - the all-or-nothing discipline the
     * multi-{@code $N} path already follows.
     */
    static Outcome ambiguous(String pattern, List<Integer> matchingIds) {
        return Outcome.Rejected.of("'" + pattern + "' matches " + matchingIds.size() + " facts ("
                + PatternAddress.idsText(matchingIds) + ") - use --all to act on all of them", pattern);
    }

    /** {@code Resolution.Invalid}: the pattern itself was refused, with the reason already worded. */
    static Outcome invalid(String message, String pattern) {
        return Outcome.Rejected.of(message, pattern);
    }
}
