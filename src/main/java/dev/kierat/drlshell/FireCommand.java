package dev.kierat.drlshell;

import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

import org.kie.api.runtime.KieSession;

import dev.kierat.drlshell.engine.RuleBaseInspector;
import dev.kierat.drlshell.memory.AgendaInspector;
import dev.kierat.drlshell.memory.AgendaInspector.FireResult;
import dev.kierat.drlshell.memory.AgendaInspector.RuleFiring;

/**
 * {@code /fire [n] [--agenda-group <g>]} (US-21, US-22): runs the agenda through {@link
 * AgendaInspector}, mapped to {@link Outcome.RulesFired}/{@link Outcome.FireFailed} for the
 * plain form, {@link Outcome.AgendaGroupFired}/{@link Outcome.AgendaGroupFireFailed} for the
 * grouped one. By the time this command can be reached, every rule installation has already
 * been made safe by {@code Shell.primeAgendaIfSafe} (US-21 task T2) — this command is never the
 * place C-10's workaround is reasoned about.
 *
 * <p>Never touches {@code FactHandleRegistry} or calls {@code session.insert} itself — any
 * mutation this command causes is only whatever the fired consequences themselves do, which is
 * the entire point of the command, not a side effect to guard against.
 *
 * <p>{@code --agenda-group <g>} sets focus only after confirming some rule actually declares
 * {@code g} ({@code RuleBaseInspector}, already built for {@code /rules}) — an unknown group
 * fires nothing and never touches focus at all (the story's own "a warning states that the
 * group has no rules; nothing fires").
 */
final class FireCommand implements ShellCommand {

    private static final String AGENDA_GROUP_FLAG = "--agenda-group";

    // D-22: a Supplier, never the KieSession itself. A session captured at construction goes on
    // being addressed after the live one is replaced — silently, because a discarded session
    // that has not been disposed still accepts every call (C-21).
    private final Supplier<KieSession> sessionSupplier;
    private final RuleBaseInspector ruleBaseInspector;

    FireCommand(Supplier<KieSession> session, RuleBaseInspector ruleBaseInspector) {
        this.sessionSupplier = session;
        this.ruleBaseInspector = ruleBaseInspector;
    }

    @Override
    public String name() {
        return "fire";
    }

    @Override
    public String syntax() {
        return "/fire [n] [--agenda-group <g>]";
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
    public Outcome execute(String arguments) {
        String trimmed = arguments.strip();
        if (trimmed.equals(AGENDA_GROUP_FLAG) || trimmed.startsWith(AGENDA_GROUP_FLAG + " ")) {
            return fireAgendaGroup(unquote(trimmed.substring(AGENDA_GROUP_FLAG.length()).strip()));
        }

        AgendaInspector.Bound bound = AgendaInspector.Bound.UNBOUNDED;
        if (!trimmed.isEmpty()) {
            Optional<Integer> parsed = parseBound(trimmed);
            if (parsed.isEmpty()) {
                // A located NoOp naming the problem (P-10), not a silent fallback to unbounded.
                return new Outcome.NoOp("'" + trimmed + "' is not a valid activation bound — expected a non-negative integer");
            }
            bound = AgendaInspector.Bound.of(parsed.get());
        }

        FireResult result = AgendaInspector.fire(session(), bound);
        return switch (result) {
            case FireResult.Completed(int total, List<RuleFiring> byRule, boolean limitReached, String consequenceOutput) ->
                    new Outcome.RulesFired(total, toOutcomeFirings(byRule), limitReached, consequenceOutput);
            case FireResult.Threw(int firedBeforeFailure, List<RuleFiring> byRule, String ruleName, String message,
                    Throwable cause, String consequenceOutput) ->
                    new Outcome.FireFailed(firedBeforeFailure, toOutcomeFirings(byRule), ruleName, message, cause,
                            consequenceOutput);
        };
    }

    private Outcome fireAgendaGroup(String group) {
        if (group.isEmpty()) {
            return new Outcome.NoOp(AGENDA_GROUP_FLAG + " requires a group name");
        }
        boolean groupDeclared = ruleBaseInspector.rules().stream()
                .anyMatch(rule -> group.equals(rule.agendaGroup()));
        if (!groupDeclared) {
            return new Outcome.NoOp("no rule declares agenda group \"" + group + "\" — nothing fires");
        }

        session().getAgenda().getAgendaGroup(group).setFocus();
        FireResult result = AgendaInspector.fire(session(), AgendaInspector.Bound.UNBOUNDED);
        return switch (result) {
            case FireResult.Completed(int total, List<RuleFiring> byRule, boolean limitReached, String consequenceOutput) ->
                    new Outcome.AgendaGroupFired(group, total, toOutcomeFirings(byRule), limitReached, consequenceOutput);
            case FireResult.Threw(int firedBeforeFailure, List<RuleFiring> byRule, String ruleName, String message,
                    Throwable cause, String consequenceOutput) ->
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

    private static List<Outcome.RuleFiring> toOutcomeFirings(List<RuleFiring> firings) {
        return firings.stream().map(f -> new Outcome.RuleFiring(f.ruleName(), f.count())).toList();
    }

    /** The live session, resolved afresh at every use — D-22. */
    private KieSession session() {
        return sessionSupplier.get();
    }
}
