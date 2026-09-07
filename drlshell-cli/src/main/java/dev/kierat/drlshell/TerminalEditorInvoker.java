package dev.kierat.drlshell;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;

import org.jline.terminal.Terminal;

/**
 * The real {@link EditorInvoker}: {@code $EDITOR}, falling back to a sensible default, run
 * against a temporary file, with the terminal paused for the subprocess's own raw-mode use and
 * resumed afterwards - the exact sequence {@code Terminal}'s own javadoc documents
 * ({@code Terminal.pause()}): {@code terminal.pause()}, {@code new
 * ProcessBuilder(editor).inheritIO().start()}, {@code process.waitFor()},
 * {@code terminal.resume()}. {@code waitFor()}'s own return value decides whether the edit is
 * taken at all ({@link EditResult.Abandoned}, US-51); {@code resume()} still runs on every path
 * out, since an abandonment must not change the terminal handback. {@code pause()}/{@code resume()} are documented no-ops on a
 * terminal that does not support them ({@code AbstractTerminal}), so calling them
 * unconditionally is always safe, including under a dumb, streams-backed {@code Terminal}.
 *
 * <p>{@code env} and {@code fallback} are constructor seams purely for testability, the same
 * discipline {@code HistoryPersistence.resolve} already established for its own env-var
 * branching: production always uses {@code System::getenv} and {@code List.of("vi")}, but a
 * test proving "no editor available" cannot rely on {@code vi} being absent from a real
 * machine, so it substitutes a command that cannot possibly exist.
 */
final class TerminalEditorInvoker implements EditorInvoker {

    private final Terminal terminal;
    private final UnaryOperator<String> env;
    private final List<String> fallback;

    TerminalEditorInvoker(Terminal terminal) {
        this(terminal, System::getenv, List.of("vi"));
    }

    TerminalEditorInvoker(Terminal terminal, UnaryOperator<String> env, List<String> fallback) {
        this.terminal = terminal;
        this.env = env;
        this.fallback = fallback;
    }

    @Override
    public EditResult invoke(String initialText) {
        List<List<String>> candidates = new ArrayList<>();
        String editor = env.apply("EDITOR");
        if (editor != null && !editor.isBlank()) {
            candidates.add(List.of(editor.strip().split("\\s+")));
        }
        candidates.add(fallback);

        Path tempFile;
        try {
            tempFile = Files.createTempFile("drlshell-edit-", ".drl");
            Files.writeString(tempFile, initialText);
        } catch (IOException e) {
            return new EditResult.Unavailable(
                    "could not create a temporary file to edit: " + e.getMessage());
        }

        try {
            for (List<String> candidate : candidates) {
                Optional<EditResult> attempt = tryLaunch(candidate, tempFile, initialText);
                if (attempt.isPresent()) {
                    return attempt.get();
                }
            }
            return new EditResult.Unavailable(
                    "no editor could be launched - set the $EDITOR environment variable to a working command");
        } finally {
            try {
                Files.deleteIfExists(tempFile);
            } catch (IOException e) {
                // Best-effort cleanup of a temp file; the OS reclaims it eventually either way,
                // and nothing downstream reads it again once invoke() has returned.
            }
        }
    }

    // The JDK's own "no such file" wording for a failed exec. Starting a process reports this
    // shape for a candidate that simply is not installed, distinct from every other start failure
    // - permission denied, a broken shebang - which names a real problem with a command the
    // author may have configured correctly. The exact wording is JVM and OS internal, not a
    // documented contract, so this is a heuristic rather than a guarantee. A wrong guess only
    // ever costs the milder of the two failure modes: falling through when it should have
    // reported, never the reverse.
    private static final Pattern NOT_INSTALLED = Pattern.compile("error[:=]\\s*2\\b");

    /** @return the result if {@code candidate} launched, or empty to try the next candidate. */
    private Optional<EditResult> tryLaunch(List<String> candidate, Path tempFile, String initialText) {
        List<String> command = new ArrayList<>(candidate);
        command.add(tempFile.toString());
        terminal.pause();
        int exitStatus;
        try {
            Process process = new ProcessBuilder(command).inheritIO().start();
            exitStatus = process.waitFor();
        } catch (IOException e) {
            if (e.getMessage() != null && NOT_INSTALLED.matcher(e.getMessage()).find()) {
                return Optional.empty();
            }
            // Exists but could not be launched - reported directly rather than silently
            // falling through to the next candidate, which would blame nothing when this one
            // is, say, not executable, and the fallback then fails too.
            return Optional.of(new EditResult.Unavailable(
                    "could not launch \"" + String.join(" ", candidate) + "\": " + e.getMessage()));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Optional.of(new EditResult.Unavailable("interrupted while waiting for the editor to exit"));
        } finally {
            terminal.resume();
        }

        // A non-zero exit is the author saying "do not take this" (vim's :cq) or an editor
        // saying "this file is not what I meant" (a crash), and both answer the same way. Read
        // before the file is: a crashed editor's file may be half-written, and comparing it
        // would be answering a question nobody asked - the answer was about the edit, not about
        // the diff. Returning rather than falling through is load-bearing too: this candidate
        // launched and answered, and the fallback would otherwise report "no changes made".
        if (exitStatus != 0) {
            return Optional.of(new EditResult.Abandoned(exitStatus));
        }

        String edited;
        try {
            edited = Files.readString(tempFile);
        } catch (IOException e) {
            return Optional.of(new EditResult.Unavailable("could not read back the edited file: " + e.getMessage()));
        }
        return Optional.of(stripTrailingNewline(edited).equals(stripTrailingNewline(initialText))
                ? new EditResult.Unchanged()
                : new EditResult.Edited(edited));
    }

    /**
     * Every editor worth using ends a saved file with a trailing newline; a snippet's own text
     * never carries one. Comparing raw strings would report "changed" for a save that altered
     * nothing a person typed - the newline the editor itself always adds.
     */
    private static String stripTrailingNewline(String text) {
        return text.endsWith("\n") ? text.substring(0, text.length() - 1) : text;
    }
}
