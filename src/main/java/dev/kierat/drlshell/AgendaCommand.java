package dev.kierat.drlshell;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import org.kie.api.runtime.rule.Match;

import dev.kierat.drlshell.engine.RuleBase;
import dev.kierat.drlshell.engine.RuleBaseInspector;
import dev.kierat.drlshell.memory.FactCodec;

/**
 * {@code /agenda} (US-22): every pending activation, grouped by agenda group, in firing order.
 *
 * <p>Reads {@link RuleBase#pendingActivations()} — a list this project maintains itself, from a
 * persistent {@code AgendaEventListener} attached for the whole life of whichever session is
 * currently live, entirely through public {@code kie-api} events ({@code matchCreated}/{@code
 * matchCancelled}/{@code afterMatchFired}). {@code kie-api}'s own {@code Agenda}/{@code
 * AgendaGroup} expose neither a listing nor a count (measured directly reading their class
 * files before writing this) — reaching for {@code kie-internal}'s {@code InternalAgenda} was
 * considered and was not necessary: the listener approach answers exactly this story's own
 * scenario without a second, internals-coupled dependency the project has already declined once
 * for a narrower question ({@code ShellCompleter}'s own "pending work is visible", US-33).
 *
 * <p>{@code RuleBaseInspector.rules()} (already built for {@code /rules}) supplies which agenda
 * group each rule belongs to — {@code null}/{@code "MAIN"} for a rule with none. Groups are
 * listed {@code MAIN} first, then every other name encountered, alphabetically; within a group,
 * entries are ordered by salience descending (a single active group's own real tie-break),
 * never firing order across groups, which depends on a focus stack {@code kie-api} does not
 * expose.
 */
final class AgendaCommand implements ShellCommand {

    private static final String MAIN = "MAIN";

    private final Supplier<RuleBase> ruleBaseSupplier;
    private final RuleBaseInspector ruleBaseInspector;
    private final FactCodec factCodec;

    AgendaCommand(Supplier<RuleBase> ruleBaseSupplier, RuleBaseInspector ruleBaseInspector, FactCodec factCodec) {
        this.ruleBaseSupplier = ruleBaseSupplier;
        this.ruleBaseInspector = ruleBaseInspector;
        this.factCodec = factCodec;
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
        // Phreak's own propagation is lazy: a fact inserted against an already-existing rule
        // does not create a Match — and so never fires this class's own matchCreated listener
        // — until something forces network evaluation (measured directly: /agenda reported
        // nothing pending for a fact inserted after its matching rule already existed, until
        // this call was added). A bound of 0 is the same genuine no-op C-10's own fix already
        // relies on elsewhere (AgendaInspector.Bound.of(0)/Shell.primeAgendaIfSafe) — it forces
        // propagation without ever firing a consequence, so /agenda never mutates anything it
        // is only meant to inspect.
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
