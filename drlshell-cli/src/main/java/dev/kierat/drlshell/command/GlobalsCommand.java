package dev.kierat.drlshell.command;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.Shell;
import dev.kierat.drlshell.definitions.SnippetKind;
import dev.kierat.drlshell.definitions.SnippetStore;
import dev.kierat.drlshell.spi.Engine;
import dev.kierat.drlshell.spi.GlobalDescriptor;
import dev.kierat.drlshell.spi.Primitive;

/**
 * {@code /globals}: every declared global, with its type and current value.
 *
 * <p>Two sources joined. {@link Engine#globals()} names every <em>declared</em> global, present
 * from the moment it is declared and before any assignment, with its current value already
 * rendered; {@code SnippetStore} says which of those are <em>currently active</em>.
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

    private final Engine engine;
    // Never a Supplier, unlike the rule base: the snippet store is never replaced.
    private final SnippetStore snippetStore;
    private final Waits waits;

    GlobalsCommand(Shell shell) {
        this.engine = shell.engine();
        this.snippetStore = shell.snippetStore();
        this.waits = Waits.of(shell);
    }

    @Override
    public String name() {
        return "globals";
    }

    @Override
    public String syntax() {
        return "/globals [--wait <duration|forever>]";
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
    public Set<Primitive> requires() {
        return Set.of(Primitive.GLOBALS);
    }

    @Override
    public Outcome execute(String arguments) {
        WaitFlag.Stripped waited = WaitFlag.strip(arguments.strip());
        if (waited.error().isPresent()) {
            return new Outcome.NoOp(waited.error().get());
        }
        Waits.Resolution resolution = waits.resolve(waited.waitValue());
        if (resolution instanceof Waits.Refused(String reason)) {
            return new Outcome.NoOp(reason);
        }
        return waits.applying(((Waits.Bound) resolution).deadline(), this::listGlobals);
    }

    private Outcome listGlobals() {
        Set<String> activeNames = snippetStore.activeByKind(SnippetKind.GLOBAL).stream()
                .map(snippet -> snippet.definedName())
                .collect(Collectors.toSet());
        List<Outcome.GlobalRow> rows = new ArrayList<>();
        for (GlobalDescriptor declared : engine.globals()) {
            if (!activeNames.contains(declared.name())) {
                continue;
            }
            rows.add(new Outcome.GlobalRow(declared.name(), declared.declaredType(), declared.renderedValue()));
        }
        return new Outcome.GlobalsListed(rows);
    }
}
