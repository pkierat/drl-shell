package dev.kierat.drlshell.command;

import java.util.Set;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.spi.Engine;
import dev.kierat.drlshell.spi.Primitive;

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

    /**
     * The {@link Primitive}s the addressed session's {@link Engine} must all {@link
     * Engine#supports support} for this command to be available (M18's {@code d-requires}) - the
     * same self-declaration discipline {@link #scope()} already established, so a command's own
     * source is the one place its needs are stated rather than a router-side table that goes
     * stale the next time a command is added. Default empty: a command reading only {@link
     * Outcome} shapes and shell-wide state (e.g. {@code /help}, {@code /history}) or one flagged
     * {@link #needsLocalContent()} declares nothing here.
     */
    default Set<Primitive> requires() {
        return Set.of();
    }

    /**
     * Whether this command reads content only a session the shell itself built has - its {@code
     * SnippetStore}, its {@code RuleBase}, its session classloader - none of which an engine this
     * shell did not build ever carries. {@code Engine#supports} cannot speak for this: it is not
     * one of the eighteen primitives, and no primitive says "was this rule base built by the
     * shell holding it." Refused above dispatch on the same footing {@link #requires()} is,
     * never derived from {@link #requires()} being empty - a command can need neither an
     * unsupported primitive nor local content and still be unconditionally available (e.g.
     * {@code /help}). Default {@code false}.
     */
    default boolean needsLocalContent() {
        return false;
    }

    /**
     * Whether this command still answers with no local content, only under different rules -
     * {@code US-43}'s third state, {@code T-5} of {@code docs/tasks/M18/us-42-us-43.adoc}
     * ({@code Q-3}'s own decision: {@code /facts <pattern>} degrades to "enumerate through the
     * engine, filter here" rather than refusing outright). Mutually exclusive with {@link
     * #needsLocalContent()} in spirit - a command answering {@code true} here is never refused
     * for missing local content, only marked {@code REDUCED} - though nothing enforces that
     * beyond a command's own honesty, the same trust {@link #requires()} and {@link
     * #needsLocalContent()} already extend. Default {@code false}: reduced answers are the
     * exception, not the rule.
     */
    default boolean reducedWithoutLocalContent() {
        return false;
    }
}
