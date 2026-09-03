package dev.kierat.drlshell.command;

import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.kie.api.runtime.KieSession;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.Shell;
import dev.kierat.drlshell.definitions.SnippetKind;
import dev.kierat.drlshell.definitions.SnippetStore;
import dev.kierat.drlshell.memory.FactCodec;

/**
 * {@code /global <name> = <expr>}: evaluates {@code expr} once through {@link
 * FactCodec#evaluateExpression} and sets the result via {@link KieSession#setGlobal}.
 *
 * <p>Neither the global's existence nor the expression's type is pre-validated here.
 * {@code setGlobal} already throws attributable exceptions for both mistakes - an undeclared
 * name, a wrong-typed value - so this maps the engine's judgement rather than duplicating it.
 *
 * <p><b>One case {@code setGlobal} cannot judge for itself: a name that was declared and then
 * dropped.</b> A global registration is sticky in the engine's own package listing, surviving
 * the removal of the resource that declared it, so {@code setGlobal} accepts the name. The
 * assignment would then reach nothing: no rule can see it, because a rule sees only its own
 * resource's preamble, which no longer declares the name. {@link #execute} therefore asks the
 * snippet store first, and refuses with the same wording {@code setGlobal} uses for a name that
 * was never declared at all - from the caller's point of view the two are the same claim.
 */
final class GlobalCommand implements ShellCommand {

    private static final Pattern ASSIGNMENT = Pattern.compile("^\\s*([A-Za-z_]\\w*)\\s*=\\s*(.*)$", Pattern.DOTALL);

    // A Supplier, never the KieSession itself - a session captured at construction is the one
    // /reset would have thrown away.
    private final Supplier<KieSession> sessionSupplier;
    private final FactCodec factCodec;
    // Never a Supplier, unlike the rule base: the snippet store is never replaced.
    private final SnippetStore snippetStore;

    GlobalCommand(Shell shell) {
        this.sessionSupplier = shell::session;
        this.factCodec = shell.factCodec();
        this.snippetStore = shell.snippetStore();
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

        // setGlobal alone cannot tell "never declared" apart from "declared, then dropped":
        // the engine keeps listing a dropped global, so it would accept the name and this would
        // report a clean assignment that reaches no rule. Checked immediately before the call it
        // guards, with the wording setGlobal itself throws for a name it has never heard of.
        if (!isActiveGlobal(name)) {
            return rejected(name, expression, "Unexpected global [" + name + "]");
        }

        try {
            session().setGlobal(name, value);
        } catch (RuntimeException e) {
            return rejected(name, expression, e.getMessage());
        }

        return new Outcome.GlobalAssigned(name, factCodec.renderAny(value));
    }

    private boolean isActiveGlobal(String name) {
        return snippetStore.activeByKind(SnippetKind.GLOBAL).stream()
                .anyMatch(snippet -> snippet.definedName().equals(name));
    }

    private static Outcome.Rejected rejected(String name, String expression, String message) {
        return Outcome.Rejected.of(message, name + " = " + expression);
    }

    /** The live session, resolved afresh at every use. */
    private KieSession session() {
        return sessionSupplier.get();
    }
}
