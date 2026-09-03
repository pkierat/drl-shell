package dev.kierat.drlshell.command;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import org.kie.api.definition.KiePackage;
import org.kie.api.definition.rule.Global;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.Shell;
import dev.kierat.drlshell.definitions.SnippetKind;
import dev.kierat.drlshell.definitions.SnippetStore;
import dev.kierat.drlshell.engine.RuleBase;
import dev.kierat.drlshell.memory.FactCodec;

/**
 * {@code /globals}: every declared global, with its type and current value.
 *
 * <p>Two APIs joined. The engine's package listing names every <em>declared</em> global, present
 * from the moment it is declared and before any assignment; the session names only the
 * <em>assigned</em> ones. A declared-but-unassigned global exists only in the first, and its
 * value renders the same way any other unset value does rather than as a special marker.
 *
 * <p><b>The engine's listing is filtered against the snippet store rather than trusted at face
 * value.</b> A global registration is sticky: once registered, the engine keeps reporting it
 * even after the one resource that declared it is removed and every dependent rewritten without
 * it. That has no functional effect - a rule submitted afterward still cannot resolve the name,
 * since it sees only what its own resource declares - but it does mean the engine is the wrong
 * source of truth for whether a global is <em>currently</em> declared. The snippet store's own
 * bookkeeping is not stale the same way.
 */
final class GlobalsCommand implements ShellCommand {

    // A Supplier, never the RuleBase itself.
    private final Supplier<RuleBase> ruleBaseSupplier;
    private final FactCodec factCodec;
    // Never a Supplier, unlike the rule base: the snippet store is never replaced.
    private final SnippetStore snippetStore;

    GlobalsCommand(Shell shell) {
        this.ruleBaseSupplier = shell::ruleBase;
        this.factCodec = shell.factCodec();
        this.snippetStore = shell.snippetStore();
    }

    @Override
    public String name() {
        return "globals";
    }

    @Override
    public String syntax() {
        return "/globals";
    }

    @Override
    public String help() {
        return "List every declared global, with its type and current value.";
    }

    @Override
    public String topic() {
        return "Working Memory";
    }

    @Override
    public String example() {
        return "/globals";
    }

    @Override
    public Outcome execute(String arguments) {
        RuleBase ruleBase = ruleBaseSupplier.get();
        Set<String> activeNames = snippetStore.activeByKind(SnippetKind.GLOBAL).stream()
                .map(snippet -> snippet.definedName())
                .collect(Collectors.toSet());
        List<Outcome.GlobalRow> rows = new ArrayList<>();
        for (Global declared : declaredGlobals(ruleBase)) {
            if (!activeNames.contains(declared.getName())) {
                continue;
            }
            Object value = ruleBase.session().getGlobals().get(declared.getName());
            rows.add(new Outcome.GlobalRow(declared.getName(), declared.getType(), factCodec.renderAny(value)));
        }
        return new Outcome.GlobalsListed(rows);
    }

    private static List<Global> declaredGlobals(RuleBase ruleBase) {
        return ruleBase.kiePackage().map(KiePackage::getGlobalVariables)
                .map(List::copyOf)
                .orElseGet(List::of);
    }
}
