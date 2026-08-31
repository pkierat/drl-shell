package dev.kierat.drlshell;

import java.util.function.Supplier;

import dev.kierat.drlshell.definitions.DiagnosticMapper;
import dev.kierat.drlshell.engine.RuleBase;
import dev.kierat.drlshell.memory.FactCodec;
import dev.kierat.drlshell.memory.QueryRunner;
import dev.kierat.drlshell.memory.QueryRunner.EvalOutcome;

/**
 * {@code /eval <expression>} (US-09): evaluates {@code arguments} once, through {@link
 * QueryRunner#evaluate}'s transient-query mechanism (D-10) — never MVEL, which is measured
 * unable to reach a DRL function at all (no loadable class exists for one, even though {@code
 * KiePackage.getFunctionNames()} reports it).
 *
 * <p>Never touches {@code FactHandleRegistry} or {@code SnippetStore}, and never fires a rule
 * — the same "reads only" discipline {@code QueryCommand} already established (US-09's own
 * "the session is not modified").
 */
final class EvalCommand implements ShellCommand {

    // D-22: a Supplier, never the RuleBase itself — a rule base captured at construction is the
    // one /reset would have thrown away.
    private final Supplier<RuleBase> ruleBaseSupplier;
    private final FactCodec factCodec;

    EvalCommand(Supplier<RuleBase> ruleBaseSupplier, FactCodec factCodec) {
        this.ruleBaseSupplier = ruleBaseSupplier;
        this.factCodec = factCodec;
    }

    @Override
    public String name() {
        return "eval";
    }

    @Override
    public String syntax() {
        return "/eval <expression>";
    }

    @Override
    public String help() {
        return "Evaluate an expression once, in the session context; the session is not "
                + "modified. A null result and a void call are indistinguishable — both print null.";
    }

    @Override
    public String topic() {
        return "Defining the Rule Base";
    }

    @Override
    public String example() {
        return "/eval discount(100, 0.2)";
    }

    @Override
    public Outcome execute(String arguments) {
        String expression = arguments.strip();
        if (expression.isEmpty()) {
            return new Outcome.NoOp("/eval requires an expression");
        }

        EvalOutcome result = QueryRunner.evaluate(ruleBaseSupplier.get(), expression);
        return switch (result) {
            case EvalOutcome.Evaluated evaluated ->
                    new Outcome.Evaluated(expression, factCodec.renderAny(evaluated.value()));
            case EvalOutcome.Rejected(var failures, var preambleLineCount) -> {
                var diagnostics = failures.stream()
                        .map(failure -> DiagnosticMapper.mapSyntheticQuery(failure, preambleLineCount, expression))
                        .toList();
                yield new Outcome.Rejected(diagnostics);
            }
            case EvalOutcome.Failed(var message) -> new Outcome.EvalFailed(expression, message);
        };
    }
}
