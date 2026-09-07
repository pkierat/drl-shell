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
}
