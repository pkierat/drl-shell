package dev.kierat.drlshell.command;

import java.util.List;
import java.util.Optional;

import org.jspecify.annotations.Nullable;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.Shell;
import dev.kierat.drlshell.definitions.Snippet;
import dev.kierat.drlshell.definitions.SnippetKind;
import dev.kierat.drlshell.definitions.SnippetStore;
import dev.kierat.drlshell.engine.RuleBaseInspector;

/**
 * {@code /rules [<name>]}: joins {@code RuleBaseInspector} (a rule's compiled attributes) with
 * {@code SnippetStore} (its id and verbatim source), matched by name.
 *
 * <p>Pure reader: never calls {@code fireAllRules()}, {@code session.insert}, or any {@code
 * RuleBase} mutator, the same discipline {@code ListCommand} already established.
 *
 * <p><b>The globals count in the overview's summary line reads {@code SnippetStore}, not {@code
 * RuleBaseInspector.counts().globals()} (post-M9 review T4, {@code C-22}).</b> A {@code global}
 * registration is sticky in {@code KiePackage.getGlobalVariables()} - it survives the removal
 * of the resource that declared it - so trusting the inspector's own count here would report a
 * global {@code /globals} (already fixed for the identical reason, {@code S5}) and {@code
 * /list} both agree is gone. The other three counts {@code RuleBaseInspector.counts()} returns
 * are not sticky the same way - a dropped rule, query, type or function genuinely disappears
 * from {@code KiePackage} after {@code RuleBase.remove}'s full rebuild - so only this one count
 * needs the correction; {@code importCount}, two lines below, already reads {@code
 * SnippetStore} directly for an unrelated reason (imports are a {@code SnippetStore} concept
 * {@code RuleBaseInspector} never touches at all).
 */
final class RulesCommand implements ShellCommand {

    private final RuleBaseInspector inspector;
    private final SnippetStore snippetStore;

    RulesCommand(Shell shell) {
        this.inspector = shell.ruleBaseInspector();
        this.snippetStore = shell.snippetStore();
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
        int globalCount = snippetStore.activeByKind(SnippetKind.GLOBAL).size();
        int importCount = snippetStore.activeByKind(SnippetKind.IMPORT).size();
        return new Outcome.RulesOverview(
                rules, counts.types(), counts.queries(), counts.functions(), globalCount, importCount);
    }

    private Outcome detail(String name) {
        return inspector.rule(name)
                .<Outcome>map(rule -> {
                    Optional<Snippet> snippet = snippetStore.activeByName(SnippetKind.RULE, name);
                    Integer snippetId = snippet.map(s -> s.id().value()).orElse(null);
                    String source = snippet.map(Snippet::verbatimSource).orElse("");
                    return new Outcome.RuleDetailShown(snippetId, rule.name(), rule.salience(), rule.agendaGroup(),
                            rule.noLoop(), rule.lockOnActive(), rule.dialect(), source);
                })
                .orElseGet(() -> new Outcome.NoOp("no such rule '" + name + "'"));
    }

    private @Nullable Integer snippetIdOf(String ruleName) {
        return snippetStore.activeByName(SnippetKind.RULE, ruleName).map(s -> s.id().value()).orElse(null);
    }
}
