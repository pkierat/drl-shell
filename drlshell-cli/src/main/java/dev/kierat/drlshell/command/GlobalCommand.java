package dev.kierat.drlshell.command;

import java.util.Set;
import java.util.List;
import java.util.function.Supplier;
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
    // US-57: /global declares Primitive.SET_GLOBAL, so the standing ask policy governs it.
    private final Confirmations confirmations;
    // Post-M19 review: the snippet store is this shell's own record of what it declared, so an
    // attached session's store is empty and the "is this global active?" guard below has to ask
    // the engine instead - otherwise every /global against an attachment is refused as unexpected.
    private final Supplier<Boolean> hasLocalContent;
    private final Waits waits;

    GlobalCommand(Shell shell) {
        this.engine = shell.engine();
        this.snippetStore = shell.snippetStore();
        this.confirmations = Confirmations.of(shell);
        this.hasLocalContent = shell::hasLocalContent;
        this.waits = Waits.of(shell);
    }

    @Override
    public String name() {
        return "global";
    }

    @Override
    public String syntax() {
        return "/global [--force] [--wait <duration|forever>] <name> = <expr>";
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
        ForceFlag.Stripped stripped = ForceFlag.strip(arguments.strip());
        boolean force = stripped.forced();
        WaitFlag.Stripped waited = WaitFlag.strip(stripped.remaining());
        if (waited.error().isPresent()) {
            return new Outcome.NoOp(waited.error().get());
        }
        Waits.Resolution resolution = waits.resolve(waited.waitValue());
        if (resolution instanceof Waits.Refused(String reason)) {
            return new Outcome.NoOp(reason);
        }
        return waits.applying(((Waits.Bound) resolution).deadline(), () -> doAssign(waited.remaining(), force));
    }

    private Outcome doAssign(String remaining, boolean force) {
        Matcher matcher = ASSIGNMENT.matcher(remaining);
        if (!matcher.matches() || matcher.group(2).isBlank()) {
            return new Outcome.NoOp("/global requires '<name> = <expr>'");
        }
        String name = matcher.group(1);
        String expression = matcher.group(2).strip();

        if (!isActiveGlobal(name)) {
            return rejected(name, expression, "Unexpected global [" + name + "]");
        }

        return confirmations.maybeAsk(force, false, "set global " + name + " = " + expression,
                List.of(), () -> assign(name, expression));
    }

    private Outcome assign(String name, String expression) {
        try {
            // Post-M19 review (Y7), FireCommand.contradiction's own reason: setGlobal answers
            // empty only for "unsupported", and the gate above dispatch was told otherwise.
            String renderedValue = engine.setGlobal(name, expression).orElseThrow(
                    () -> new EngineRefusedException("this engine declares it supports set_global and then "
                            + "performed none - its supports() and setGlobal() disagree, which is the "
                            + "connector's own defect"));
            return new Outcome.GlobalAssigned(name, renderedValue);
        } catch (EngineRefusedException e) {
            return rejected(name, expression, e.getMessage());
        }
    }

    /**
     * Whether {@code name} is a global this session can assign to. A session this shell built
     * knows from its own {@code SnippetStore}, which is the authority there ({@code C-22}: the
     * engine's own listing keeps reporting a global whose resource is gone). An attached session
     * has no store of its own, so the engine's own listing is the only authority available - and
     * is the right one, since nothing this shell did declared those globals.
     */
    private boolean isActiveGlobal(String name) {
        if (!hasLocalContent.get()) {
            return engine.globals().stream().anyMatch(global -> global.name().equals(name));
        }
        return snippetStore.activeByKind(SnippetKind.GLOBAL).stream()
                .anyMatch(snippet -> snippet.definedName().equals(name));
    }

    private static Outcome.Rejected rejected(String name, String expression, String message) {
        return Outcome.Rejected.of(message, name + " = " + expression);
    }
}
