package dev.kierat.drlshell.command;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.Shell;
import dev.kierat.drlshell.spi.Engine;
import dev.kierat.drlshell.spi.FireReport;
import dev.kierat.drlshell.spi.Primitive;

/**
 * {@code /fire [n] | --agenda-group <g>}: runs the agenda through {@link Engine}. By the time
 * this command can be reached, every resource installation has already flushed the engine's lazy
 * propagation, so this command never has to reason about it.
 *
 * <p><b>The two forms are mutually exclusive, not composable.</b> Dispatch checks whether the
 * whole argument starts with {@code --agenda-group} before trying to parse a bound, so
 * {@code /fire 1 --agenda-group g} fails as an invalid bound and {@code /fire --agenda-group g
 * 1} fails as an unknown group named {@code "g 1"}. The syntax line says so plainly rather than
 * advertising a combination nothing here supports.
 *
 * <p>Never touches the fact-handle registry and never inserts. Any mutation this command causes
 * is whatever the fired consequences do, which is the point of the command rather than a side
 * effect to guard against.
 *
 * <p>{@code --agenda-group <g>} reports "nothing fires" both for an unknown group and, on some
 * other engine, for the primitive being unsupported at all - {@link Engine#fireAgendaGroup}'s own
 * contract does not distinguish them, since neither leaves anything for the author to act on
 * differently.
 */
final class FireCommand implements ShellCommand {

    private static final String AGENDA_GROUP_FLAG = "--agenda-group";

    private final Engine engine;

    FireCommand(Shell shell) {
        this.engine = shell.engine();
    }

    @Override
    public String name() {
        return "fire";
    }

    @Override
    public String syntax() {
        return "/fire [n] | --agenda-group <g>";
    }

    @Override
    public String help() {
        return "Fire eligible rule activations: all of them, at most n, or only one agenda group.";
    }

    @Override
    public String topic() {
        return "Working Memory";
    }

    @Override
    public String example() {
        return "/fire";
    }

    @Override
    public Set<Primitive> requires() {
        return Set.of(Primitive.FIRE, Primitive.FIRE_AGENDA_GROUP);
    }

    @Override
    public Outcome execute(String arguments) {
        String trimmed = arguments.strip();
        if (trimmed.equals(AGENDA_GROUP_FLAG) || trimmed.startsWith(AGENDA_GROUP_FLAG + " ")) {
            return fireAgendaGroup(unquote(trimmed.substring(AGENDA_GROUP_FLAG.length()).strip()));
        }

        int bound = -1;
        if (!trimmed.isEmpty()) {
            Optional<Integer> parsed = parseBound(trimmed);
            if (parsed.isEmpty()) {
                // A located warning naming the problem, not a silent fallback to unbounded.
                return new Outcome.NoOp("'" + trimmed + "' is not a valid activation bound - expected a non-negative integer");
            }
            bound = parsed.get();
        }

        FireReport result = engine.fire(bound).orElseThrow(() -> new IllegalStateException(
                "the local engine always supports fire - unreachable"));
        return switch (result) {
            case FireReport.Completed(int total, List<FireReport.RuleFiring> byRule, boolean limitReached,
                    String consequenceOutput) ->
                    new Outcome.RulesFired(total, toOutcomeFirings(byRule), limitReached, consequenceOutput);
            case FireReport.Failed(int firedBeforeFailure, List<FireReport.RuleFiring> byRule, String ruleName,
                    String message, Throwable cause, String consequenceOutput) ->
                    new Outcome.FireFailed(firedBeforeFailure, toOutcomeFirings(byRule), ruleName, message, cause,
                            consequenceOutput);
        };
    }

    private Outcome fireAgendaGroup(String group) {
        if (group.isEmpty()) {
            return new Outcome.NoOp(AGENDA_GROUP_FLAG + " requires a group name");
        }
        Optional<FireReport> result = engine.fireAgendaGroup(group);
        if (result.isEmpty()) {
            return new Outcome.NoOp("no rule declares agenda group \"" + group + "\" - nothing fires");
        }
        return switch (result.get()) {
            case FireReport.Completed(int total, List<FireReport.RuleFiring> byRule, boolean limitReached,
                    String consequenceOutput) ->
                    new Outcome.AgendaGroupFired(group, total, toOutcomeFirings(byRule), limitReached,
                            consequenceOutput);
            case FireReport.Failed(int firedBeforeFailure, List<FireReport.RuleFiring> byRule, String ruleName,
                    String message, Throwable cause, String consequenceOutput) ->
                    new Outcome.AgendaGroupFireFailed(group, firedBeforeFailure, toOutcomeFirings(byRule), ruleName,
                            message, cause, consequenceOutput);
        };
    }

    private static String unquote(String text) {
        return text.length() >= 2 && text.startsWith("\"") && text.endsWith("\"")
                ? text.substring(1, text.length() - 1)
                : text;
    }

    private static Optional<Integer> parseBound(String text) {
        try {
            int value = Integer.parseInt(text);
            return value < 0 ? Optional.empty() : Optional.of(value);
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    private static List<Outcome.RuleFiring> toOutcomeFirings(List<FireReport.RuleFiring> firings) {
        return firings.stream().map(f -> new Outcome.RuleFiring(f.ruleName(), f.count())).toList();
    }
}
