package dev.kierat.drlshell;

/**
 * A single {@code /command} (solution-design.adoc D-8). Deliberately narrower than D-8's
 * fuller sketch — no completion hints, no argument-parsing framework — because {@code /insert}
 * (US-16 task T7), the one caller this interface exists for so far, needs neither: its
 * arguments are one opaque string until {@code FactCodec} parses them. Tab completion and
 * generated {@code /help} text (US-33, US-05) are later consumers of {@link #name()},
 * {@link #syntax()} and {@link #help()}, not built ahead of them (P-4).
 */
public interface ShellCommand {

    /** The command's name, without the leading {@code /} — the key {@link CommandRegistry} dispatches on. */
    String name();

    /** One-line usage, e.g. {@code "/insert <value>[; <value>]"}. */
    String syntax();

    /** A short description of what the command does. */
    String help();

    /** Runs the command against its raw argument string — everything after the name, unparsed. */
    Outcome execute(String arguments);
}
