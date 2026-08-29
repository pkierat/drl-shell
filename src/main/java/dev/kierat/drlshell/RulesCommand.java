package dev.kierat.drlshell;

import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;

import dev.kierat.drlshell.definitions.Snippet;
import dev.kierat.drlshell.definitions.SnippetKind;
import dev.kierat.drlshell.definitions.SnippetStore;
import dev.kierat.drlshell.engine.RuleBaseInspector;

/**
 * {@code /rules [<name>]} (US-28): the registry's ninth entry, and the one command that
 * performs `D-19`'s own join — {@code RuleBaseInspector} for a rule's compiled attributes,
 * {@code SnippetStore} for its id and verbatim source, matched by name.
 *
 * <p>Pure reader: never calls {@code fireAllRules()}, {@code session.insert}, or any {@code
 * RuleBase} mutator, the same discipline {@code ListCommand} (US-26) already established for
 * this Epic.
 */
final class RulesCommand implements ShellCommand {

    private final RuleBaseInspector inspector;
    private final SnippetStore snippetStore;

    RulesCommand(RuleBaseInspector inspector, SnippetStore snippetStore) {
        this.inspector = inspector;
        this.snippetStore = snippetStore;
    }

    @Override
    public String name() {
        return "rules";
    }

    @Override
    public String syntax() {
        return "/rules [<name>]";
    }

    @Override
    public String help() {
        return "Summarise the compiled rule base, or show one rule's full attributes and source.";
    }

    @Override
    public String topic() {
        return "Introspection and Persistence";
    }

    @Override
    public String example() {
        return "/rules adult";
    }

    @Override
    public Outcome execute(String arguments) {
        String trimmed = arguments.strip();
        return trimmed.isEmpty() ? overview() : detail(trimmed);
    }

    private Outcome overview() {
        List<Outcome.RuleSummary> rules = inspector.rules().stream()
                .map(rule -> new Outcome.RuleSummary(
                        snippetIdOf(rule.name()), rule.name(), rule.salience(), rule.agendaGroup()))
                .toList();
        RuleBaseInspector.Counts counts = inspector.counts();
        int importCount = snippetStore.activeByKind(SnippetKind.IMPORT).size();
        return new Outcome.RulesOverview(
                rules, counts.types(), counts.queries(), counts.functions(), counts.globals(), importCount);
    }

    private Outcome detail(String name) {
        return inspector.rule(name)
                .<Outcome>map(rule -> {
                    Optional<Snippet> snippet = snippetStore.activeByName(name);
                    OptionalInt snippetId = snippet.map(s -> OptionalInt.of(s.id().value())).orElse(OptionalInt.empty());
                    String source = snippet.map(Snippet::verbatimSource).orElse("");
                    return new Outcome.RuleDetailShown(snippetId, rule.name(), rule.salience(), rule.agendaGroup(),
                            rule.noLoop(), rule.lockOnActive(), rule.dialect(), source);
                })
                .orElseGet(() -> new Outcome.NoOp("no such rule '" + name + "'"));
    }

    private OptionalInt snippetIdOf(String ruleName) {
        return snippetStore.activeByName(ruleName).map(s -> OptionalInt.of(s.id().value())).orElse(OptionalInt.empty());
    }
}
