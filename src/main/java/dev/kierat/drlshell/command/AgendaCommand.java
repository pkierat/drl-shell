package dev.kierat.drlshell.command;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import org.kie.api.runtime.rule.Match;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.Shell;
import dev.kierat.drlshell.engine.RuleBase;
import dev.kierat.drlshell.engine.RuleBaseInspector;
import dev.kierat.drlshell.memory.FactCodec;

/**
 * {@code /agenda}: lists every pending activation, grouped by agenda group, in firing order.
 *
 * <p>Reads a list maintained from a listener attached for the whole life of whichever session is
 * currently live, entirely through public engine events. The engine's public agenda interfaces
 * expose neither a listing nor a count, which is why this listener exists instead of a
 * dependency on an internal one.
 *
 * <p>Which agenda group each rule belongs to comes from the rule base inspector. Groups are
 * listed with the main group first, then every other name alphabetically; within a group,
 * entries are ordered by salience descending. Not firing order across groups, which depends on
 * a focus stack the engine does not expose.
 */
final class AgendaCommand implements ShellCommand {

    private static final String MAIN = "MAIN";

    private final Supplier<RuleBase> ruleBaseSupplier;
    private final RuleBaseInspector ruleBaseInspector;
    private final FactCodec factCodec;

    AgendaCommand(Shell shell) {
        this.ruleBaseSupplier = shell::ruleBase;
        this.ruleBaseInspector = shell.ruleBaseInspector();
        this.factCodec = shell.factCodec();
    }

    @Override
    public String name() {
        return "agenda";
    }

    @Override
    public String syntax() {
        return "/agenda";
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
    public Outcome execute(String arguments) {
        RuleBase ruleBase = ruleBaseSupplier.get();
        // Propagation is lazy: a fact inserted against an already-existing rule creates no
        // match, and so never reaches this class's listener, until something forces network
        // evaluation. A bound of zero forces propagation without firing a consequence, so this
        // never mutates what it is only meant to inspect.
        ruleBase.session().fireAllRules(0);

        Map<String, String> groupByRuleName = new LinkedHashMap<>();
        for (RuleBaseInspector.RuleAttributes rule : ruleBaseInspector.rules()) {
            groupByRuleName.put(rule.name(), rule.agendaGroup() == null ? MAIN : rule.agendaGroup());
        }

        Map<String, List<Match>> byGroup = new LinkedHashMap<>();
        for (Match match : ruleBase.pendingActivations()) {
            String group = groupByRuleName.getOrDefault(match.getRule().getName(), MAIN);
            byGroup.computeIfAbsent(group, ignored -> new ArrayList<>()).add(match);
        }

        List<String> orderedGroups = new ArrayList<>(byGroup.keySet());
        orderedGroups.sort(AgendaCommand::compareGroups);

        List<Outcome.PendingActivationGroup> groups = new ArrayList<>();
        for (String group : orderedGroups) {
            List<Match> matches = new ArrayList<>(byGroup.get(group));
            matches.sort(Comparator.comparingInt(Match::getSalience).reversed());
            List<Outcome.PendingActivation> activations = matches.stream()
                    .map(match -> new Outcome.PendingActivation(match.getRule().getName(),
                            match.getObjects().stream().map(factCodec::renderAny).toList()))
                    .toList();
            groups.add(new Outcome.PendingActivationGroup(group, activations));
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
