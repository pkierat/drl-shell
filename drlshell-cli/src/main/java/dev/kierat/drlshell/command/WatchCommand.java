package dev.kierat.drlshell.command;

import java.time.Duration;
import java.util.Optional;
import java.util.Set;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.Shell;
import dev.kierat.drlshell.spi.Primitive;

/**
 * {@code /watch [--wait <duration|forever>]}: opens a block of commands armed to run together at
 * an operation boundary, closed with {@code /end} ({@code M24 T-7}, US-62). Only ever reached by
 * {@code Shell.execute} while nothing else is pending - {@code Shell.continueWatching} is where
 * every subsequent line in the block, including {@code /end} and {@code /cancel}, is actually
 * handled; this command's own job is only to resolve {@code --wait} once and open the buffer.
 *
 * <p>{@code requires() = Set.of(Primitive.AWAIT)}, unlike {@code /facts}'s own inline {@code
 * supports} check: unlike a plain read, this command is meaningless without it - {@code d-local}'s
 * own "watching the local engine is meaningless when the author is the one driving it" - so
 * {@code CommandAvailability}'s ordinary gate is the whole of the refusal, with no special case.
 */
final class WatchCommand implements ShellCommand {

    private final Shell shell;
    private final Waits waits;

    WatchCommand(Shell shell) {
        this.shell = shell;
        this.waits = Waits.of(shell);
    }

    @Override
    public String name() {
        return "watch";
    }

    @Override
    public String syntax() {
        return "/watch [--wait <duration|forever>]";
    }

    @Override
    public String help() {
        return "Open a block of commands armed to run together at an operation boundary, closed with /end.";
    }

    @Override
    public String topic() {
        return "Working Memory";
    }

    @Override
    public String example() {
        return "/watch --wait 5m";
    }

    @Override
    public Set<Primitive> requires() {
        return Set.of(Primitive.AWAIT);
    }

    @Override
    public Outcome execute(String arguments) {
        WaitFlag.Stripped waited = WaitFlag.strip(arguments.strip());
        if (waited.error().isPresent()) {
            return new Outcome.NoOp(waited.error().get());
        }
        if (!waited.remaining().isEmpty()) {
            return new Outcome.NoOp("/watch takes no arguments besides --wait");
        }
        Waits.Resolution resolution = waits.resolve(waited.waitValue());
        if (resolution instanceof Waits.Refused(String reason)) {
            return new Outcome.NoOp(reason);
        }
        Optional<Duration> deadline = ((Waits.Bound) resolution).deadline();
        if (deadline.isEmpty()) {
            return new Outcome.NoOp(
                    "a /watch block needs an explicit --wait in a script - there is no default bound to fall back to");
        }
        shell.startWatchBlock(deadline.get());
        return new Outcome.NoOp("Watch block open - add commands, each carrying --after=<op> or --before=<op> "
                + "(one operation and phase per block), then /end. /cancel discards it.");
    }
}
