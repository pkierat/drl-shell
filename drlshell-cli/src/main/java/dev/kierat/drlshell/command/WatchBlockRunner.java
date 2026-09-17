package dev.kierat.drlshell.command;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.Shell;
import dev.kierat.drlshell.spi.AwaitResult;
import dev.kierat.drlshell.spi.Engine;
import dev.kierat.drlshell.spi.OperationBoundary;

/**
 * {@code M24 T-7} (US-62): {@code /watch ... /end}'s own close - validates every buffered line,
 * arms one {@link Engine#await}, asks once if anything in the block mutates, then runs the whole
 * list inside the window {@code await} opened. {@code Shell} holds no reference to this class
 * beyond a call at {@code /end}; it is stateless, built fresh each time, the same shape {@link
 * Waits}/{@link Confirmations} already have.
 *
 * <p><b>One shared operation type per block, one shared phase.</b> The plan's own transcript
 * shows a block mixing {@code --before} and {@code --after} on the identical type - not offered
 * here: {@code JdiEngine.await} already refuses {@code Phase.BEFORE} outright ({@code
 * d-after-first}), so a block containing one would only ever fail once armed. Refusing it here,
 * at validation, names the reason before anything is armed rather than after - the same "refuse
 * rather than guess" discipline the block's other three rules already follow. A block whose own
 * lines name two different operation types is refused for the identical reason: "on FIRE" is one
 * report line, not a list.
 */
public final class WatchBlockRunner {

    /**
     * This class's own reporting-level bound - independent of, and not required to equal,
     * {@code JdiAttachment}'s identical-valued watchdog ({@code d-budget}: "generous... 5 s").
     * The JDI-side watchdog protects the target even if this loop itself hangs; this bound is
     * what lets the report say accurately which actions ran before the list gave up on its own.
     */
    private static final Duration REPORTING_HOLD_BUDGET = Duration.ofSeconds(5);

    private final Shell shell;
    private final Engine engine;
    private final Confirmations confirmations;

    public static WatchBlockRunner of(Shell shell) {
        return new WatchBlockRunner(shell, shell.engine(), Confirmations.of(shell));
    }

    private WatchBlockRunner(Shell shell, Engine engine, Confirmations confirmations) {
        this.shell = shell;
        this.engine = engine;
        this.confirmations = confirmations;
    }

    private record ArmedAction(String name, ShellCommand command, String remaining) {
    }

    public Outcome close(List<String> lines, Duration deadline) {
        if (lines.isEmpty()) {
            return new Outcome.NoOp("/watch block has no actions - nothing was armed");
        }

        List<ArmedAction> armed = new ArrayList<>();
        OperationBoundary.OperationType sharedType = null;
        for (String line : lines) {
            String stripped = line.strip();
            Optional<String> name = commandName(stripped);
            Optional<ShellCommand> command = name.flatMap(shell.commandRegistry()::find);
            if (command.isEmpty()) {
                return new Outcome.NoOp("'" + stripped + "' is not a known command - nothing was armed");
            }
            BoundaryFlag.Stripped boundaryStripped = BoundaryFlag.strip(argumentsOf(stripped));
            if (boundaryStripped.error().isPresent()) {
                return new Outcome.NoOp(boundaryStripped.error().get() + " (in '" + stripped + "') - nothing was armed");
            }
            if (boundaryStripped.boundary().isEmpty()) {
                return new Outcome.NoOp(
                        "'" + stripped + "' has no --after=<op> - an action inside a watch block always needs one, "
                                + "nothing was armed");
            }
            OperationBoundary boundary = boundaryStripped.boundary().get();
            if (boundary.phase() == OperationBoundary.Phase.BEFORE) {
                return new Outcome.NoOp("'" + stripped
                        + "' carries --before, which is not yet offered - only --after is (in '" + stripped
                        + "') - nothing was armed");
            }
            if (sharedType == null) {
                sharedType = boundary.type();
            } else if (sharedType != boundary.type()) {
                return new Outcome.NoOp("a /watch block triggers on one operation - found both '"
                        + describe(sharedType) + "' and '" + describe(boundary.type()) + "' - nothing was armed");
            }
            armed.add(new ArmedAction(name.get(), command.get(), boundaryStripped.remaining()));
        }

        OperationBoundary.OperationType type = sharedType;
        boolean hasWrite = armed.stream()
                .anyMatch(action -> !Collections.disjoint(action.command().requires(), CommandAvailability.WRITE_PRIMITIVES));
        Supplier<Outcome> commit = () -> run(type, deadline, armed);
        if (!hasWrite) {
            return commit.get();
        }
        String action = "run " + armed.size() + " action(s) on " + describe(type) + ": " + armed.stream()
                .map(a -> "/" + a.name() + " " + a.remaining()).collect(Collectors.joining("; "));
        return confirmations.maybeAsk(false, true, action, List.of(), commit);
    }

    /**
     * Arms one {@link Engine#await}, then runs each action in order through {@link
     * Shell#execute} - a fresh top-level line, not a direct call to the command, so history
     * recording and every other {@code Shell.execute} concern apply to each action exactly as
     * they would if the author had typed it themselves. {@code --force} is prepended to a
     * mutating action's own replay so its own, independent {@code Confirmations.maybeAsk} never
     * asks a second time - this block's own single question at {@link #close} already covers it.
     */
    private Outcome run(OperationBoundary.OperationType type, Duration deadline, List<ArmedAction> armed) {
        AwaitResult result = engine.await(new OperationBoundary(type, OperationBoundary.Phase.AFTER), deadline);
        if (result == AwaitResult.NOT_TRIGGERED) {
            return new Outcome.WatchNotTriggered(describe(type));
        }
        List<Outcome> results = new ArrayList<>();
        boolean releasedByBudget = false;
        long deadlineNanos = System.nanoTime() + REPORTING_HOLD_BUDGET.toNanos();
        try {
            for (ArmedAction action : armed) {
                if (System.nanoTime() >= deadlineNanos) {
                    releasedByBudget = true;
                    break;
                }
                boolean isWrite = !Collections.disjoint(action.command().requires(), CommandAvailability.WRITE_PRIMITIVES);
                String replay = "/" + action.name() + " " + (isWrite ? "--force " : "") + action.remaining();
                results.add(shell.execute(replay).orElseGet(() -> new Outcome.NoOp("no result")));
            }
        } finally {
            engine.resume();
        }
        return new Outcome.WatchCompleted(describe(type), results, releasedByBudget);
    }

    private static String describe(OperationBoundary.OperationType type) {
        return type.name().toLowerCase(Locale.ROOT).replace('_', '-');
    }

    private static Optional<String> commandName(String stripped) {
        if (stripped.length() < 2 || stripped.charAt(0) != '/') {
            return Optional.empty();
        }
        String withoutSlash = stripped.substring(1);
        int spaceIndex = withoutSlash.indexOf(' ');
        return Optional.of(spaceIndex == -1 ? withoutSlash : withoutSlash.substring(0, spaceIndex));
    }

    private static String argumentsOf(String stripped) {
        int spaceIndex = stripped.indexOf(' ');
        return spaceIndex == -1 ? "" : stripped.substring(spaceIndex + 1).strip();
    }
}
