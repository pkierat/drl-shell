package dev.kierat.drlshell;

import java.util.function.Supplier;

/**
 * {@code /reset [--facts]} (US-03): the registry's fourteenth entry, and the first user-visible
 * consumer of the session-supplier indirection (D-22) — {@code Shell.replaceRuleBase()}, built
 * as a package-private test seam three tasks ago specifically so this command could be proved
 * before it existed.
 *
 * <p>Carries no logic of its own beyond dispatch: both branches are {@link Supplier}s bound to
 * {@code Shell} itself (D-22's own safe shape — a bound reference to the receiver a swap
 * <em>replaces</em> is the defect; a bound reference to {@code Shell}, which a swap never
 * touches, is not), the same no-argument-vs-{@code add} dispatch {@code ClasspathCommand} already
 * uses for its own two branches.
 */
final class ResetCommand implements ShellCommand {

    private final Supplier<Outcome> fullReset;
    private final Supplier<Outcome> factsReset;

    ResetCommand(Supplier<Outcome> fullReset, Supplier<Outcome> factsReset) {
        this.fullReset = fullReset;
        this.factsReset = factsReset;
    }

    @Override
    public String name() {
        return "reset";
    }

    @Override
    public String syntax() {
        return "/reset [--facts]";
    }

    @Override
    public String help() {
        return "Wipe the session back to its starting state, or retract only its facts.";
    }

    @Override
    public String topic() {
        return "Session Lifecycle";
    }

    @Override
    public String example() {
        return "/reset";
    }

    @Override
    public Outcome execute(String arguments) {
        String trimmed = arguments.strip();
        if (trimmed.isEmpty()) {
            return fullReset.get();
        }
        if (trimmed.equals("--facts")) {
            return factsReset.get();
        }
        // The same shape ClasspathCommand's own unrecognized-argument branch uses: name what
        // was given rather than guess what was meant.
        return new Outcome.NoOp("'" + trimmed + "' is not a recognized /reset argument — "
                + "expected nothing, or '--facts'");
    }
}
