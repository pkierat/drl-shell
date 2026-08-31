package dev.kierat.drlshell;

import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

import org.kie.api.runtime.KieSession;

import dev.kierat.drlshell.memory.AgendaInspector;
import dev.kierat.drlshell.memory.AgendaInspector.FireResult;
import dev.kierat.drlshell.memory.AgendaInspector.RuleFiring;

/**
 * {@code /fire [n]} (US-21): runs the agenda through {@link AgendaInspector}, mapped to {@link
 * Outcome.RulesFired} or {@link Outcome.FireFailed}. By the time this command can be reached,
 * every rule installation has already been made safe by {@code Shell.primeAgendaIfSafe}
 * (US-21 task T2) — this command is never the place C-10's workaround is reasoned about.
 *
 * <p>Never touches {@code FactHandleRegistry} or calls {@code session.insert} itself — any
 * mutation this command causes is only whatever the fired consequences themselves do, which is
 * the entire point of the command, not a side effect to guard against.
 */
final class FireCommand implements ShellCommand {

    // D-22: a Supplier, never the KieSession itself. A session captured at construction goes on
    // being addressed after the live one is replaced — silently, because a discarded session
    // that has not been disposed still accepts every call (C-21).
    private final Supplier<KieSession> sessionSupplier;

    FireCommand(Supplier<KieSession> session) {
        this.sessionSupplier = session;
    }

    @Override
    public String name() {
        return "fire";
    }

    @Override
    public String syntax() {
        return "/fire [n]";
    }

    @Override
    public String help() {
        return "Fire eligible rule activations: all of them, or at most n.";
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
