package dev.kierat.drlshell.command;

import java.util.List;

import org.kie.api.runtime.KieSession;
import org.kie.api.runtime.rule.FactHandle;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.PatternAddress;
import dev.kierat.drlshell.memory.FactHandleRegistry;

/**
 * What every command that addresses a fact - by id or by pattern - has to decide before it acts:
 * whether a resolved handle still names a live fact, and what to answer when a pattern resolves
 * to nothing, to too much, or to something the compiler refused.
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
 * <p><b>Not on {@link FactHandleRegistry}</b> either, for {@link #isLive}: that class is
 * deliberately session-unaware, which is the very reason an entry can outlive the fact it points
 * at and this check has to exist.
 */
final class FactAddressing {

    private FactAddressing() {
    }

    /**
     * Whether {@code handle} still names a live fact. A registry entry can outlive the fact it
     * points at: a rule's consequence can retract a fact without ever passing through this shell,
     * and the registry - deliberately session-unaware, and only ever adding - goes on mapping the
     * id to a handle the session now answers {@code null} for.
     *
     * <p>Left unchecked, that reaches the fact codec with a null fact and throws out of
     * {@code Shell.execute}, terminating the shell and taking the whole session with it. This
     * check turns it into an ordinary "unknown or has been retracted" rejection.
     */
    static boolean isLive(KieSession session, FactHandle handle) {
        return session.getObject(handle) != null;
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
