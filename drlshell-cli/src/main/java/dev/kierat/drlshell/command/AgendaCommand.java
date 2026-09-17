package dev.kierat.drlshell.command;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.Shell;
import dev.kierat.drlshell.spi.Engine;
import dev.kierat.drlshell.spi.PendingActivation;
import dev.kierat.drlshell.spi.Primitive;
import dev.kierat.drlshell.spi.RuleDescriptor;

/**
 * {@code /agenda}: lists every pending activation, grouped by agenda group, in firing order.
 *
 * <p>{@link Engine#pendingActivations()} already forces propagation (C-10) before reading, so
 * this command never needs to. Which agenda group each rule belongs to comes from {@link
 * Engine#rules()}. Groups are listed with the main group first, then every other name
 * alphabetically; within a group, entries are ordered by salience descending. Not firing order
 * across groups, which depends on a focus stack the engine does not expose.
 */
final class AgendaCommand implements ShellCommand {

    private static final String MAIN = "MAIN";

    private final Engine engine;
    private final Waits waits;

    AgendaCommand(Shell shell) {
        this.engine = shell.engine();
        this.waits = Waits.of(shell);
    }

    @Override
    public String name() {
        return "agenda";
    }

    @Override
    public String syntax() {
        return "/agenda [--wait <duration|forever>]";
    }

    @Override
    public String help() {
        return "List pending rule activations, grouped by agenda group, in firing order.";
    }

    @Override
    public String topic() {
        return "Working Memory";
    }

    @Override
    public String example() {
        return "/agenda";
    }

    @Override
    public Set<Primitive> requires() {
        return Set.of(Primitive.RULES, Primitive.PENDING_ACTIVATIONS);
    }

    @Override
    public Outcome execute(String arguments) {
        WaitFlag.Stripped waited = WaitFlag.strip(arguments.strip());
        if (waited.error().isPresent()) {
            return new Outcome.NoOp(waited.error().get());
        }
        Waits.Resolution resolution = waits.resolve(waited.waitValue());
        if (resolution instanceof Waits.Refused(String reason)) {
            return new Outcome.NoOp(reason);
        }
        return waits.applying(((Waits.Bound) resolution).deadline(), this::listAgenda);
    }

    private Outcome listAgenda() {
        Map<String, String> groupByRuleName = new LinkedHashMap<>();
        for (RuleDescriptor rule : engine.rules()) {
            groupByRuleName.put(rule.name(), rule.agendaGroup() == null ? MAIN : rule.agendaGroup());
        }

        Map<String, List<PendingActivation>> byGroup = new LinkedHashMap<>();
        for (PendingActivation activation : engine.pendingActivations()) {
            String group = groupByRuleName.getOrDefault(activation.ruleName(), MAIN);
            byGroup.computeIfAbsent(group, ignored -> new ArrayList<>()).add(activation);
        }

        List<String> orderedGroups = new ArrayList<>(byGroup.keySet());
        orderedGroups.sort(AgendaCommand::compareGroups);

        List<Outcome.PendingActivationGroup> groups = new ArrayList<>();
        for (String group : orderedGroups) {
            List<PendingActivation> activations = new ArrayList<>(byGroup.get(group));
            activations.sort(Comparator.comparingInt(PendingActivation::salience).reversed());
            List<Outcome.PendingActivation> outcomeActivations = activations.stream()
                    .map(activation -> new Outcome.PendingActivation(
                            activation.ruleName(), activation.matchedFacts()))
                    .toList();
            groups.add(new Outcome.PendingActivationGroup(group, outcomeActivations));
        }

        return new Outcome.AgendaListed(groups);
    }

    private static int compareGroups(String a, String b) {
        if (a.equals(MAIN)) {
            return b.equals(MAIN) ? 0 : -1;
        }
        if (b.equals(MAIN)) {
            return 1;
        }
        return a.compareTo(b);
    }
}
