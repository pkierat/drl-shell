package dev.kierat.drlshell.command;

import java.util.function.BiFunction;
import java.util.function.Supplier;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.Shell;

/**
 * {@code /set} and {@code /set <name> <value>}: shell-side settings, kept apart from every
 * rule-base command in this registry - a setting survives {@code /reset}; a global does not.
 *
 * <p>Carries no logic of its own beyond dispatch, {@code ResetCommand}'s own shape: both
 * branches are bound to {@code Shell} itself, never to a value a swap could make stale.
 */
final class SetCommand implements ShellCommand {

    private final Supplier<Outcome> list;
    private final BiFunction<String, String, Outcome> change;

    SetCommand(Shell shell) {
        this.list = shell::listSettings;
        this.change = shell::changeSetting;
    }

    @Override
    public String name() {
        return "set";
    }

    @Override
    public String syntax() {
        return "/set [<name> <value>]";
    }

    @Override
    public String help() {
        return "List shell settings, or change one - kept separate from rule-base state.";
    }

    @Override
    public String topic() {
        return "Session Lifecycle";
    }

    @Override
    public String example() {
        return "/set table.max-width 120";
    }

    @Override
    public Outcome execute(String arguments) {
        String trimmed = arguments.strip();
        if (trimmed.isEmpty()) {
            return list.get();
        }

        int firstSpace = trimmed.indexOf(' ');
        String value = firstSpace < 0 ? "" : trimmed.substring(firstSpace + 1).strip();
        if (value.isEmpty()) {
            return new Outcome.NoOp("/set requires '<name> <value>', or nothing to list settings");
        }
        String name = trimmed.substring(0, firstSpace);
        return change.apply(name, value);
    }

    /** {@code Q-19}'s {@code D-3}: a setting is shell-wide, not per session. */
    @Override
    public Scope scope() {
        return Scope.SHELL;
    }
}
