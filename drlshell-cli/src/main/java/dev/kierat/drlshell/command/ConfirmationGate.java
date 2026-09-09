package dev.kierat.drlshell.command;

/**
 * {@code US-56}'s {@code d-ask-where}: the one place "run it, or ask first?" is decided, from
 * four inputs - the standing {@code ask} policy, whether the addressed session has local content
 * ({@code Shell.hasLocalContent()}), whether {@code --force} was given on this one command, and
 * whether the command has its own independent reason to ask (e.g. {@code /drop}'s live facts).
 * {@code /delete}, {@code /update} and {@code /drop} each call {@link #shouldAsk} and branch on
 * the answer; none of them reads {@link Policy} or the policy setting itself.
 *
 * <p>Pure and stateless - like {@link CommandAvailability}, testable with no {@code Shell}, no
 * registry and no connector at all.
 */
public final class ConfirmationGate {

    private ConfirmationGate() {
    }

    /**
     * The four values {@code Settings}' own {@code ask} key accepts ({@code Settings.ASK_VALUES}
     * - kept in step by hand, since {@code Settings} lives beneath this package and does not
     * reference it). {@link #parse} is the one place a raw setting value becomes one of these.
     */
    public enum Policy { NONE, LOCAL, REMOTE, ALL }

    /** {@code rawValue} is assumed already validated ({@code Settings.set} refuses anything else). */
    public static Policy parse(String rawValue) {
        return switch (rawValue) {
            case "none" -> Policy.NONE;
            case "local" -> Policy.LOCAL;
            case "remote" -> Policy.REMOTE;
            case "all" -> Policy.ALL;
            default -> throw new IllegalArgumentException(
                    "'" + rawValue + "' is not a recognised ask policy - Settings should have refused it already");
        };
    }

    /**
     * Whether a mutation on the addressed session must pause for a "yes"/"no" answer before it
     * runs.
     *
     * <p>Two ways out are checked first and win outright: {@code --force} ({@code D-21}'s "skip
     * this one question", which {@code US-56} extends to every mutating command rather than
     * narrowing it) and {@code --ask=none}, which {@code US-56} defines as having the effect of
     * {@code --force} everywhere. Both therefore skip the command's <em>own</em> reason to ask
     * (the facts a {@code /drop} would retract) as well as the policy's.
     *
     * <p>Short of those two, the command's own reason is asked regardless of which policy value
     * is set - composed with the policy rather than replaced by it, which is what makes
     * {@code /drop} on a local session ask exactly once under {@code --ask=all} instead of twice.
     */
    public static boolean shouldAsk(Policy policy, boolean hasLocalContent, boolean force, boolean ownReason) {
        if (force || policy == Policy.NONE) {
            return false;
        }
        if (ownReason) {
            return true;
        }
        return switch (policy) {
            case NONE -> false; // unreachable - handled above; kept for the switch's own exhaustiveness
            case LOCAL -> hasLocalContent;
            case REMOTE -> !hasLocalContent;
            case ALL -> true;
        };
    }
}
