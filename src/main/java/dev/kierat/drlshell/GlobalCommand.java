package dev.kierat.drlshell;

import java.util.List;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.kie.api.runtime.KieSession;

import dev.kierat.drlshell.memory.FactCodec;

/**
 * {@code /global <name> = <expr>} (US-11): evaluates {@code expr} once through {@link
 * FactCodec#evaluateExpression} — the same mechanism `US-23`'s named-query invocation already
 * uses for a query argument, its second real caller — and sets it via {@link
 * KieSession#setGlobal}.
 *
 * <p>Neither the global's own existence nor the expression's own type is pre-validated: {@code
 * setGlobal} already throws two attributable {@code RuntimeException}s for exactly those
 * mistakes (an undeclared name, a wrong-typed value), measured
 * (`docs/tasks/M5/milestone-a-complete-rule-language.adoc`'s own {@code <<globals-hazards>>}) —
 * mapping the engine's own judgement rather than duplicating it, `US-23`'s own choice for a
 * query argument's type.
 */
final class GlobalCommand implements ShellCommand {

    private static final Pattern ASSIGNMENT = Pattern.compile("^\\s*([A-Za-z_]\\w*)\\s*=\\s*(.*)$", Pattern.DOTALL);

    // D-22: a Supplier, never the KieSession itself — a session captured at construction is the
    // one /reset would have thrown away.
    private final Supplier<KieSession> sessionSupplier;
    private final FactCodec factCodec;

    GlobalCommand(Supplier<KieSession> sessionSupplier, FactCodec factCodec) {
        this.sessionSupplier = sessionSupplier;
        this.factCodec = factCodec;
    }

    @Override
    public String name() {
        return "global";
    }

    @Override
    public String syntax() {
        return "/global <name> = <expr>";
    }

    @Override
    public String help() {
        return "Assign a value to a declared global.";
    }

    @Override
    public String topic() {
        return "Working Memory";
    }

    @Override
    public String example() {
        return "/global auditLog = new java.util.ArrayList()";
    }

    @Override
    public Outcome execute(String arguments) {
        Matcher matcher = ASSIGNMENT.matcher(arguments);
        if (!matcher.matches() || matcher.group(2).isBlank()) {
            return new Outcome.NoOp("/global requires '<name> = <expr>'");
        }
        String name = matcher.group(1);
        String expression = matcher.group(2).strip();

        Object value;
        try {
            value = factCodec.evaluateExpression(expression);
        } catch (RuntimeException e) {
            return rejected(name, expression, e.getMessage());
        }

        try {
            session().setGlobal(name, value);
        } catch (RuntimeException e) {
            return rejected(name, expression, e.getMessage());
        }

        return new Outcome.GlobalAssigned(name, factCodec.renderAny(value));
    }

    private static Outcome.Rejected rejected(String name, String expression, String message) {
        return new Outcome.Rejected(List.of(new Outcome.Diagnostic(
                null, message, 1, null, name + " = " + expression)));
    }

    /** The live session, resolved afresh at every use — D-22. */
    private KieSession session() {
        return sessionSupplier.get();
    }
}
