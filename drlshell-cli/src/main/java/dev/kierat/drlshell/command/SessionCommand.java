package dev.kierat.drlshell.command;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.Shell;

/**
 * {@code US-58}: {@code /session}'s own declaration - its name, syntax, help, topic and example -
 * so {@code /help}'s listing, {@code /help session} and {@code CommandRegistry.suggest}'s spelling
 * correction all see it, exactly as they see every other command.
 *
 * <p><b>It does not handle {@code /session}.</b> {@code SessionRouter} answers every
 * {@code /session} line above {@code Shell.execute}, because switching or minting a session needs
 * {@code SessionRegistry} and no single {@link Shell} is ever handed one ({@code D-1},
 * {@code D-7}) - that is unchanged, and this class exists precisely so that being answered up
 * there costs nothing in discoverability. Registering the declaration is what avoids the
 * alternative: a second, hand-maintained table of "commands the router owns" inside
 * {@code HelpCommand}, which is the stale-list defect shape {@code ScriptRunner}'s own note in
 * {@code CLAUDE.md} records.
 *
 * <p>{@link #execute} is therefore unreachable in a shell that has a router - every line the
 * registry could dispatch here was intercepted first. It answers the usage line rather than
 * throwing, because "unreachable" is a claim about the current wiring, not a law, and the
 * honest answer to a {@code /session} nobody routed is what the author would have needed anyway.
 *
 * <p>{@link Scope#SHELL}, declared here for the reason {@code HistoryCommand} and
 * {@code SetCommand} declare it: a session cannot be addressed at a session.
 */
final class SessionCommand implements ShellCommand {

    static final String USAGE = "usage: /session [<id|alias> | new [--alias <name>] | "
            + "close <id|alias> | rename <id|alias> <new-alias> | list]";

    SessionCommand(Shell shell) {
        // Declaration only - SessionRouter holds everything this command would need.
    }

    @Override
    public String name() {
        return "session";
    }

    @Override
    public String syntax() {
        return "/session [<id|alias> | new [--alias <name>] | close <id|alias> "
                + "| rename <id|alias> <new-alias> | list]";
    }

    @Override
    public String help() {
        return "List live sessions, switch to one, or create, close or rename one.";
    }

    @Override
    public String topic() {
        return "Session Lifecycle";
    }

    @Override
    public String example() {
        return "/session new --alias api";
    }

    @Override
    public Scope scope() {
        return Scope.SHELL;
    }

    @Override
    public Outcome execute(String arguments) {
        return new Outcome.NoOp(USAGE);
    }
}
