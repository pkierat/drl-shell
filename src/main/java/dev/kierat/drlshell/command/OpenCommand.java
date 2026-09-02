package dev.kierat.drlshell.command;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.ScriptRunner;
import dev.kierat.drlshell.Shell;

/**
 * {@code /open <path>}: reads a file, replays every line through {@link ScriptRunner} exactly
 * as if it had been typed, and reports a summary.
 *
 * <p>Never touches {@link ScriptRunner} for a missing or unreadable file - the check runs
 * first, so a bad path never replays anything and the session is left exactly as it was.
 */
final class OpenCommand implements ShellCommand {

    private final Function<String, Optional<Outcome>> executor;
    private final BooleanSupplier isPending;

    OpenCommand(Shell shell) {
        this.executor = shell::execute;
        this.isPending = shell::isPending;
    }

    @Override
    public String name() {
        return "open";
    }

    @Override
    public String syntax() {
        return "/open <path>";
    }

    @Override
    public String help() {
        return "Load a .drl file or a shell script, replaying every line as if typed.";
    }

    @Override
    public String topic() {
        return "Introspection and Persistence";
    }

    @Override
    public String example() {
        return "/open rules.drl";
    }

    @Override
    public Outcome execute(String arguments) {
        String trimmed = arguments.strip();
        if (trimmed.isEmpty()) {
            return new Outcome.NoOp("/open requires a file path");
        }

        Path path;
        try {
            path = Path.of(trimmed);
        } catch (InvalidPathException e) {
            // R14 (post-M7 code review): the same guard ClasspathCommand.add already has -
            // Path.of throws for a path no filesystem could ever hold (an embedded NUL byte,
            // say), and Outcome.FileLoadRefused already says something more useful than
            // Shell.execute's own generic backstop would.
            return new Outcome.FileLoadRefused(trimmed, "not a usable path");
        }
        List<String> lines;
        try {
            lines = Files.readAllLines(path);
        } catch (IOException e) {
            return new Outcome.FileLoadRefused(trimmed, e.getMessage());
        }

        ScriptRunner.Result result = ScriptRunner.run(lines, executor, isPending);
        List<Outcome.FileLoadFailure> failures = result.failures().stream()
                .map(failure -> new Outcome.FileLoadFailure(failure.fileLine(), failure.diagnostics()))
                .toList();
        return new Outcome.FileLoaded(trimmed, result.succeeded(), result.failed(), failures);
    }
}
