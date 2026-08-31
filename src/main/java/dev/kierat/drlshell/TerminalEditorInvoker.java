package dev.kierat.drlshell;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;

import org.jline.terminal.Terminal;

/**
 * The real {@link EditorInvoker} (US-13): {@code $EDITOR}, falling back to a sensible
 * default, run against a temporary file, with the terminal paused for the subprocess's own
 * raw-mode use and resumed afterwards — the exact sequence {@code Terminal}'s own javadoc
 * documents (jline-terminal 3.30.16, {@code Terminal.pause()}): {@code terminal.pause()},
 * {@code new ProcessBuilder(editor).inheritIO().start()}, {@code process.waitFor()},
 * {@code terminal.resume()}. Confirmed directly against a real {@code Terminal} rather than
 * assumed from the javadoc alone (P-3): {@code pause()}/{@code resume()} are documented
 * no-ops on a terminal that does not support them ({@code AbstractTerminal}, jline-terminal
 * sources), so calling them unconditionally is always safe, including under the dumb,
 * streams-backed {@code Terminal} this project's own tests build.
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
                EditResult attempt = tryLaunch(candidate, tempFile, initialText);
                if (attempt != null) {
                    return attempt;
                }
            }
            return new EditResult.Unavailable(
                    "no editor could be launched — set the $EDITOR environment variable to a working command");
        } finally {
            try {
                Files.deleteIfExists(tempFile);
            } catch (IOException e) {
                // Best-effort cleanup of a temp file; the OS reclaims it eventually either way,
                // and nothing downstream reads it again once invoke() has returned.
            }
        }
    }

    /** @return the result if {@code candidate} launched, or {@code null} to try the next one. */
    private EditResult tryLaunch(List<String> candidate, Path tempFile, String initialText) {
        List<String> command = new ArrayList<>(candidate);
        command.add(tempFile.toString());
        terminal.pause();
        try {
            Process process = new ProcessBuilder(command).inheritIO().start();
            process.waitFor();
        } catch (IOException e) {
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new EditResult.Unavailable("interrupted while waiting for the editor to exit");
        } finally {
            terminal.resume();
        }

        String edited;
        try {
            edited = Files.readString(tempFile);
        } catch (IOException e) {
            return new EditResult.Unavailable("could not read back the edited file: " + e.getMessage());
        }
        return stripTrailingNewline(edited).equals(stripTrailingNewline(initialText))
                ? new EditResult.Unchanged()
                : new EditResult.Edited(edited);
    }

    /**
     * Every editor worth using ends a saved file with a trailing newline; this project's own
     * snippet text never carries one. Comparing raw strings would report "changed" for a save
     * that altered nothing a person typed — the newline the editor itself always adds.
     */
    private static String stripTrailingNewline(String text) {
        return text.endsWith("\n") ? text.substring(0, text.length() - 1) : text;
    }
}
