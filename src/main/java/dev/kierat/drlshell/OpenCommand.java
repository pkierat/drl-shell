package dev.kierat.drlshell;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

/**
 * {@code /open <path>} (US-30): reads a file, replays every line through {@link
 * ScriptRunner} exactly as if it had been typed, and reports a summary.
 *
 * <p>Deliberately takes {@code Shell::execute}/{@code Shell::isPending} as function
 * references, not a {@link Shell} — the same narrow-interface discipline every other
 * command in this project already follows (D-8) — bound to {@code this} in {@code Shell}'s
 * own constructor, the same pattern {@code this::activeImportedTypeNames}/
 * {@code this::resetSession} already use for the same reason: neither is invoked before
 * construction completes.
 *
 * <p>Never touches {@link ScriptRunner} for a missing or unreadable file — the check runs
 * first, so a bad path never replays anything and the session is left exactly as it was
 * (P-6).
 */
final class OpenCommand implements ShellCommand {

    private final Function<String, Optional<Outcome>> executor;
    private final BooleanSupplier isPending;

    OpenCommand(Function<String, Optional<Outcome>> executor, BooleanSupplier isPending) {
        this.executor = executor;
        this.isPending = isPending;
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

        Path path = Path.of(trimmed);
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
