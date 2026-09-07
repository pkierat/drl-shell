package dev.kierat.drlshell.command;

import java.util.function.Supplier;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.Shell;

/**
 * {@code /reset [--facts]}: wipes the session back to its starting state, or retracts only its
 * facts.
 *
 * <p>Carries no logic beyond dispatch. Both branches are suppliers bound to the shell itself: a
 * bound reference to the receiver a swap <em>replaces</em> would be the defect, while a bound
 * reference to the shell, which a swap never touches, is not.
 */
final class ResetCommand implements ShellCommand {

    private final Supplier<Outcome> fullReset;
    private final Supplier<Outcome> factsReset;

    ResetCommand(Shell shell) {
        this.fullReset = shell::resetSession;
        this.factsReset = shell::resetFacts;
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
    public boolean needsLocalContent() {
        return true;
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
        return new Outcome.NoOp("'" + trimmed + "' is not a recognized /reset argument - "
                + "expected nothing, or '--facts'");
    }
}
