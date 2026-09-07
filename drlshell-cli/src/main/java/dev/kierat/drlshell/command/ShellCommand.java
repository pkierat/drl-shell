package dev.kierat.drlshell.command;

import dev.kierat.drlshell.Outcome;

/**
 * A single {@code /command}. Deliberately narrow - no completion hints, no argument-parsing
 * framework - because a command's arguments are one opaque string until the command itself
 * parses them (e.g. {@code /insert}'s arguments are handed to {@code FactCodec}). {@link
 * #topic()} and {@link #example()} exist for {@code /help}; {@link #name()} and {@link
 * #syntax()} are also read by Tab completion.
 */
public interface ShellCommand {

    /** The command's name, without the leading {@code /} - the key {@link CommandRegistry} dispatches on. */
    String name();

    /** One-line usage, e.g. {@code "/insert <value>[; <value>]"}. */
    String syntax();

    /** A short description of what the command does. */
    String help();

    /** The topic grouping {@code /help} lists this command under, e.g. "Working Memory". */
    String topic();

    /** One concrete, runnable invocation, for {@code /help <command>}'s detail view. */
    String example();

    /** Runs the command against its raw argument string - everything after the name, unparsed. */
    Outcome execute(String arguments);

    /**
     * Whether {@code --session} may address this command at a session other than the current
     * target ({@code Q-19}'s {@code D-3}). Declared by the command itself, not a list kept
     * elsewhere - the same reason {@code ScriptRunner}'s own note in {@code CLAUDE.md} gives for
     * judging a line structurally rather than enumerating cases: a second description of the
     * truth goes stale the next time a command is added. Defaults {@link Scope#SESSION};
     * {@code /history}, {@code /!} and {@code /set} override it to {@link Scope#SHELL} and
     * {@code SessionRouter} refuses an address on those, naming why, rather than silently
     * ignoring it.
     */
    default Scope scope() {
        return Scope.SESSION;
    }

    /** What {@link #scope()} answers. */
    enum Scope {
        /** Addressable with {@code --session <id|alias>} - what every command is unless stated otherwise. */
        SESSION,
        /** Belongs to the shell as a whole, not to any one session - {@code --session} is refused. */
        SHELL
    }
}
