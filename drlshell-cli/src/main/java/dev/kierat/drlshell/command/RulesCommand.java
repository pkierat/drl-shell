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
 * {@code /rules [<name>]}: joins the rule base inspector, for a rule's compiled attributes,
 * with the snippet store, for its id and verbatim source, matched by name.
 *
 * <p>Pure reader: never fires, never inserts, never mutates the rule base.
 *
 * <p><b>The globals count in the summary line comes from the snippet store, not from the
 * inspector.</b> A global registration is sticky in the engine's own package listing, surviving
 * the removal of the resource that declared it, so the inspector's count would report a global
 * that {@code /globals} and {@code /list} both agree is gone. The inspector's other three
 * counts are not sticky that way - a dropped rule, query, type or function genuinely
 * disappears - so only this one needs correcting. The import count already reads the snippet
 * store for an unrelated reason: imports are a snippet-store concept the inspector never sees.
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
        return "Summarize the compiled rule base, or show one rule's full attributes and source.";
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
    public boolean needsLocalContent() {
        return true;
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
