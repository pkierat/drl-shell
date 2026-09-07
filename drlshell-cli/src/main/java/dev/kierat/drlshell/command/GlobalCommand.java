package dev.kierat.drlshell.command;

import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.Shell;
import dev.kierat.drlshell.definitions.SnippetKind;
import dev.kierat.drlshell.definitions.SnippetStore;
import dev.kierat.drlshell.spi.Engine;
import dev.kierat.drlshell.spi.EngineRefusedException;
import dev.kierat.drlshell.spi.Primitive;

/**
 * {@code /global <name> = <expr>}: evaluates {@code expr} and assigns it through {@link
 * Engine#setGlobal}.
 *
 * <p><b>One case {@link Engine#setGlobal} cannot judge for itself: a name that was declared and
 * then dropped.</b> A global registration is sticky in the engine's own package listing,
 * surviving the removal of the resource that declared it, so an engine's own assignment primitive
 * would accept the name. The assignment would then reach nothing: no rule can see it, because a
 * rule sees only its own resource's preamble, which no longer declares the name. {@link #execute}
 * therefore asks the snippet store first, refusing with the wording an engine uses for a name it
 * has never heard of at all - from the caller's point of view the two are the same claim.
 *
 * <p>This check now runs <em>before</em> the expression is evaluated, not after (a deliberate,
 * minimal change from this command's pre-SPI shape, per M16's own T-8): {@link Engine#setGlobal}
 * evaluates and assigns in one call, so there is no point between the two left to check anything
 * against. A malformed expression against an inactive global therefore now reports "unexpected
 * global" rather than the expression's own error - untested before this change, and named here
 * rather than left silent.
 */
final class GlobalCommand implements ShellCommand {

    private static final Pattern ASSIGNMENT = Pattern.compile("^\\s*([A-Za-z_]\\w*)\\s*=\\s*(.*)$", Pattern.DOTALL);

    private final Engine engine;
    // Never a Supplier, unlike the rule base: the snippet store is never replaced.
    private final SnippetStore snippetStore;

    GlobalCommand(Shell shell) {
        this.engine = shell.engine();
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
    public Set<Primitive> requires() {
        return Set.of(Primitive.SET_GLOBAL);
    }

    @Override
    public Outcome execute(String arguments) {
        Matcher matcher = ASSIGNMENT.matcher(arguments);
        if (!matcher.matches() || matcher.group(2).isBlank()) {
            return new Outcome.NoOp("/global requires '<name> = <expr>'");
        }
        String name = matcher.group(1);
        String expression = matcher.group(2).strip();

        if (!isActiveGlobal(name)) {
            return rejected(name, expression, "Unexpected global [" + name + "]");
        }

        try {
            String renderedValue = engine.setGlobal(name, expression).orElseThrow(() -> new IllegalStateException(
                    "the local engine always supports setGlobal - unreachable"));
            return new Outcome.GlobalAssigned(name, renderedValue);
        } catch (EngineRefusedException e) {
            return rejected(name, expression, e.getMessage());
        }
    }

    private boolean isActiveGlobal(String name) {
        return snippetStore.activeByKind(SnippetKind.GLOBAL).stream()
                .anyMatch(snippet -> snippet.definedName().equals(name));
    }

    private static Outcome.Rejected rejected(String name, String expression, String message) {
        return Outcome.Rejected.of(message, name + " = " + expression);
    }
}
