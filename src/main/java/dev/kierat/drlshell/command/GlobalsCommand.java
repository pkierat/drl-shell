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
 * <p>Two different APIs, joined: {@code KiePackage.getGlobalVariables()} names every
 * <em>declared</em> global, present from the moment it is declared, before any assignment;
 * {@code session.getGlobals()} names only the <em>assigned</em> ones. A declared-but-unassigned
 * global exists only in the first - {@code session.getGlobals().get(name)} answers {@code null}
 * for it, rendered the same way any other unset value already is, not a special marker.
 *
 * <p>{@link RuleBase#kiePackage()}, not a literal {@code "shell"} package name read a second
 * time - the same centralising role that method already plays for {@code RuleBaseInspector},
 * so no other class needs to know the literal.
 *
 * <p><b>Filtered against {@code SnippetStore}, not read from {@code KiePackage} alone
 * (post-M8 review S5, {@code C-22}).</b> A global registration is sticky at the engine level -
 * measured directly: once registered, {@code KiePackage.getGlobalVariables()} keeps reporting
 * it even after the one resource that declared it is removed and every dependent rewritten
 * without it, the same class of engine stickiness {@code C-20} already found for an import's
 * simple-name binding. Unlike {@code C-20}, this has no functional effect - a rule submitted
 * afterward still genuinely cannot resolve the name (its own preamble no longer declares it,
 * and a rule sees only what its own resource declares, {@code C-1}) - it only means {@code
 * KiePackage} is the wrong source of truth for whether a global is <em>currently</em> declared.
 * {@code SnippetStore}'s own {@code ACTIVE}/{@code DROPPED} bookkeeping is not stale the same
 * way, so this class asks it instead of trusting the engine's own listing at face value.
 */
final class GlobalsCommand implements ShellCommand {

    // A Supplier, never the RuleBase itself.
    private final Supplier<RuleBase> ruleBaseSupplier;
    private final FactCodec factCodec;
    // Never a Supplier, unlike RuleBase: SnippetStore is never replaced, only RuleBase is.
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
