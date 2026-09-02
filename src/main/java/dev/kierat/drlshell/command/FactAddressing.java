package dev.kierat.drlshell.command;

import java.util.List;

import org.kie.api.runtime.KieSession;
import org.kie.api.runtime.rule.FactHandle;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.PatternAddress;
import dev.kierat.drlshell.memory.FactHandleRegistry;

/**
 * What every command that addresses a fact - by {@code $N} or by pattern - has to decide before
 * it acts: whether a resolved handle still names a live fact, and what to answer when a pattern
 * resolves to nothing, to too much, or to something the compiler refused.
 *
 * <p>{@code /delete} and {@code /update} carried private, byte-identical copies of all of this:
 * the same liveness check under the same fifteen-line Javadoc, and the same three
 * {@link PatternAddress.Resolution} refusal wordings, down to the "use --all to act on all of
 * them" text built twice. {@code /facts} shares the {@link #invalid} arm and, deliberately, none
 * of the others - a read-only listing answers an empty listing rather than a warning, and cannot
 * be ambiguous at all.
 *
 * <p><b>Not on {@link PatternAddress}</b>, whose own class Javadoc states it never touches
 * {@link Outcome} - "the wording a caller gives {@code Resolution.Invalid} is that caller's own
 * choice". That boundary stands; this is the callers agreeing among themselves, on their own
 * side of it, and it is why each command still writes its own exhaustive {@code switch} over the
 * four resolutions rather than handing the whole decision away. The {@code Resolved} arm - what
 * the command actually does - stays where it can be read beside the refusals it shares.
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
     * points at: a rule's own consequence can call {@code delete($p)}, retracting the fact
     * without ever passing through this shell, and {@link FactHandleRegistry} - deliberately
     * session-unaware, and whose {@code reconcile} only ever <em>adds</em> - goes on mapping
     * {@code $n} to a handle {@code KieSession.getObject} now answers {@code null} for.
     *
     * <p>Left unchecked, the retracted case reaches {@code FactCodec} with a {@code null} fact
     * and throws a raw {@code NullPointerException} that propagates out of {@code Shell.execute}
     * and terminates the shell, taking the whole session with it (C-21) - this check is what
     * turns that into an ordinary "unknown or has been retracted" rejection.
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
