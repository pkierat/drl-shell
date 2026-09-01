package dev.kierat.drlshell.command;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

import org.kie.api.definition.KiePackage;
import org.kie.api.definition.rule.Global;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.Shell;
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
 */
final class GlobalsCommand implements ShellCommand {

    // A Supplier, never the RuleBase itself.
    private final Supplier<RuleBase> ruleBaseSupplier;
    private final FactCodec factCodec;

    GlobalsCommand(Shell shell) {
        this.ruleBaseSupplier = shell::ruleBase;
        this.factCodec = shell.factCodec();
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
        List<Outcome.GlobalRow> rows = new ArrayList<>();
        for (Global declared : declaredGlobals(ruleBase)) {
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
