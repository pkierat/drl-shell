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
     * runs. {@code --force} always wins outright - {@code D-21}'s "skip this one question," which
     * {@code US-56} extends to every mutating command rather than narrowing it. Short of that, the
     * command's own reason to ask (facts a {@code /drop} would retract) is asked regardless of
     * policy - composed with the policy, never replaced by it, so {@code --ask=none} still cannot
     * silently discard facts the command itself flagged as worth a second look... except that it
     * can: {@code --ask=none} is defined to have the effect of {@code --force} everywhere, so it
     * is checked first, ahead of the command's own reason, exactly as {@code --force} is.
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
