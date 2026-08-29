package dev.kierat.drlshell;

/**
 * A single {@code /command} (solution-design.adoc D-8). Deliberately narrower than D-8's
 * fuller sketch — no completion hints, no argument-parsing framework — because {@code /insert}
 * (US-16 task T7), the one caller this interface exists for so far, needs neither: its
 * arguments are one opaque string until {@code FactCodec} parses them. {@link #topic()} and
 * {@link #example()} exist for {@code /help} (US-05); Tab completion (US-33) is a later
 * consumer of {@link #name()} and {@link #syntax()}, not built ahead of it (P-4).
 */
public interface ShellCommand {

    /** The command's name, without the leading {@code /} — the key {@link CommandRegistry} dispatches on. */
    String name();

    /** One-line usage, e.g. {@code "/insert <value>[; <value>]"}. */
    String syntax();

    /** A short description of what the command does. */
    String help();

    /** The Epic-level grouping {@code /help} lists this command under (US-05), e.g. "Working Memory". */
    String topic();

    /** One concrete, runnable invocation, for {@code /help <command>}'s detail view (US-05). */
    String example();

    /** Runs the command against its raw argument string — everything after the name, unparsed. */
    Outcome execute(String arguments);
}
