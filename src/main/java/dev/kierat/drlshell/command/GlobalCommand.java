package dev.kierat.drlshell.command;

import java.util.List;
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
 * FactCodec#evaluateExpression} - the same mechanism a named query's own argument evaluation
 * uses - and sets it via {@link KieSession#setGlobal}.
 *
 * <p>Neither the global's own existence nor the expression's own type is pre-validated against
 * a second, independently-maintained check: {@code setGlobal} already throws two attributable
 * {@code RuntimeException}s for exactly those mistakes (an undeclared name, a wrong-typed
 * value) - mapping the engine's own judgement rather than duplicating it, the same choice made
 * for a named query argument's type.
 *
 * <p><b>One case {@code setGlobal} cannot judge for itself: a name that was declared and then
 * dropped (post-M9 review T5, {@code C-22}).</b> A {@code global} registration is sticky in
 * {@code KiePackage.getGlobalVariables()} - it survives the removal of the resource that
 * declared it - so {@code setGlobal} accepts the name and this command would otherwise report a
 * clean {@code GlobalAssigned} for an assignment that reaches nothing: no rule can see it
 * ({@code C-1} - a rule sees only its own resource's preamble, which no longer declares the
 * name), and {@code /globals}/{@code /list} both already say it is gone ({@code S5}'s own
 * fix). {@link #execute} checks {@code snippetStore.activeByKind(GLOBAL)} first, the same
 * cross-check {@code S5} applied to {@code GlobalsCommand}, and refuses with the identical
 * wording {@code setGlobal} itself uses for a name that was never declared at all - the two are
 * the same claim from the caller's point of view, and deserve the same message.
 */
final class GlobalCommand implements ShellCommand {

    private static final Pattern ASSIGNMENT = Pattern.compile("^\\s*([A-Za-z_]\\w*)\\s*=\\s*(.*)$", Pattern.DOTALL);

    // A Supplier, never the KieSession itself - a session captured at construction is the one
    // /reset would have thrown away.
    private final Supplier<KieSession> sessionSupplier;
    private final FactCodec factCodec;
    // Never a Supplier, unlike RuleBase: SnippetStore is never replaced, only RuleBase is -
    // GlobalsCommand's own precedent (S5).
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

        // post-M9 review T5: setGlobal alone cannot tell "never declared" apart from "declared,
        // then dropped" - C-22's stickiness means KiePackage still lists the dropped name, so
        // setGlobal accepts it and this would otherwise report a clean assignment that reaches
        // no rule. Checked here, immediately before the call it guards, with the identical
        // wording setGlobal itself throws for a name it has never heard of at all.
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
        return new Outcome.Rejected(List.of(new Outcome.Diagnostic(
                null, message, 1, null, name + " = " + expression)));
    }

    /** The live session, resolved afresh at every use. */
    private KieSession session() {
        return sessionSupplier.get();
    }
}
