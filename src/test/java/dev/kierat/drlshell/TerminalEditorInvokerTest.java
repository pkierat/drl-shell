package dev.kierat.drlshell;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.jline.terminal.Terminal;
import org.jline.terminal.TerminalBuilder;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@link TerminalEditorInvoker} against a real {@link Terminal} and a real {@code
 * Process} - never a mock of either: the whole point of this class is the sequence
 * {@code Terminal.pause()}, {@code ProcessBuilder(...).inheritIO().start()}, {@code
 * process.waitFor()}, {@code Terminal.resume()}, and a mocked collaborator would only prove
 * this class calls a mock correctly, not that a real subprocess and a real (if dumb, streams-
 * backed) terminal actually cooperate. The "editor" itself is always a real, ordinary,
 * always-available command (never the real {@code $EDITOR}) so the outcome is deterministic
 * on any machine this suite runs on.
 */
class TerminalEditorInvokerTest {

    @TempDir
    Path tempDir;

    private Terminal dumbTerminal() throws Exception {
        return TerminalBuilder.builder()
                .streams(new ByteArrayInputStream(new byte[0]), new ByteArrayOutputStream())
                .system(false)
                .dumb(true)
                .build();
    }

    @Test
    @DisplayName("$EDITOR names a real command that changes the file: reported as Edited with the new content")
    void editorThatChangesTheFileIsReported() throws Exception {
        Path savedContent = tempDir.resolve("saved.drl");
        Files.writeString(savedContent, "rule \"fixed\" when then end");

        try (Terminal terminal = dumbTerminal()) {
            TerminalEditorInvoker invoker = new TerminalEditorInvoker(terminal,
                    name -> "EDITOR".equals(name) ? "cp " + savedContent : null, List.of("true"));

            EditResult result = invoker.invoke("rule \"draft\" when then end");

            assertThat(result).isInstanceOfSatisfying(EditResult.Edited.class,
                    edited -> assertThat(edited.content()).isEqualTo("rule \"fixed\" when then end"));
        }
    }

    @Test
    @DisplayName("The editor exits without changing the file's content: reported as Unchanged")
    void editorThatDoesNotChangeTheFileIsUnchanged() throws Exception {
        try (Terminal terminal = dumbTerminal()) {
            // "true" ignores its own argument (the temp file path) and exits 0, changing nothing.
            TerminalEditorInvoker invoker = new TerminalEditorInvoker(terminal, name -> null, List.of("true"));

            EditResult result = invoker.invoke("rule \"draft\" when then end");

            assertThat(result).isInstanceOf(EditResult.Unchanged.class);
        }
    }

    @Test
    @DisplayName("A trailing newline the editor itself adds on save is not, by itself, a change")
    void trailingNewlineAloneIsNotAChange() throws Exception {
        Path savedContent = tempDir.resolve("same-plus-newline.drl");
        Files.writeString(savedContent, "rule \"draft\" when then end\n");

        try (Terminal terminal = dumbTerminal()) {
            TerminalEditorInvoker invoker = new TerminalEditorInvoker(terminal,
                    name -> "EDITOR".equals(name) ? "cp " + savedContent : null, List.of("true"));

            EditResult result = invoker.invoke("rule \"draft\" when then end");

            assertThat(result).isInstanceOf(EditResult.Unchanged.class);
        }
    }

    @Test
    @DisplayName("Neither $EDITOR nor the fallback can be launched: reported as Unavailable, "
            + "naming how to configure one")
    void neitherEditorNorFallbackCanBeLaunchedIsUnavailable() throws Exception {
        try (Terminal terminal = dumbTerminal()) {
            TerminalEditorInvoker invoker = new TerminalEditorInvoker(terminal,
                    name -> "no-such-editor-binary-either-xyz",
                    List.of("no-such-fallback-binary-xyz"));

            EditResult result = invoker.invoke("rule \"draft\" when then end");

            assertThat(result).isInstanceOfSatisfying(EditResult.Unavailable.class,
                    unavailable -> assertThat(unavailable.reason()).containsIgnoringCase("EDITOR"));
        }
    }

    @Test
    @DisplayName("$EDITOR names a real, existing file with no execute permission - "
            + "reported as Unavailable naming the actual launch failure, not the generic "
            + "'no editor could be launched' message that blames nothing")
    void editorThatExistsButCannotBeLaunchedIsReportedDirectly() throws Exception {
        Path notExecutable = tempDir.resolve("not-executable.sh");
        Files.writeString(notExecutable, "#!/bin/sh\necho hi\n");
        assertThat(notExecutable.toFile().setExecutable(false)).isTrue();

        try (Terminal terminal = dumbTerminal()) {
            TerminalEditorInvoker invoker = new TerminalEditorInvoker(terminal,
                    name -> "EDITOR".equals(name) ? notExecutable.toString() : null,
                    List.of("no-such-fallback-binary-xyz"));

            EditResult result = invoker.invoke("rule \"draft\" when then end");

            assertThat(result).isInstanceOfSatisfying(EditResult.Unavailable.class,
                    unavailable -> assertThat(unavailable.reason())
                            .as("names the configured $EDITOR itself, not a generic fallback message")
                            .contains(notExecutable.toString()));
        }
    }

    @Test
    @DisplayName("$EDITOR is unset (blank): the built-in fallback is used instead")
    void blankEditorFallsBackToTheDefault() throws Exception {
        Path savedContent = tempDir.resolve("via-fallback.drl");
        Files.writeString(savedContent, "rule \"from-fallback\" when then end");

        try (Terminal terminal = dumbTerminal()) {
            // EDITOR resolves to blank/whitespace, which must be treated as unset, not as a
            // (broken) command literally named "" - the same convention HistoryPersistence's
            // own blank-override handling already established for a different env var.
            TerminalEditorInvoker invoker = new TerminalEditorInvoker(terminal, name -> "   ",
                    List.of("cp", savedContent.toString()));

            EditResult result = invoker.invoke("rule \"draft\" when then end");

            assertThat(result).isInstanceOfSatisfying(EditResult.Edited.class,
                    edited -> assertThat(edited.content()).isEqualTo("rule \"from-fallback\" when then end"));
        }
    }

    @Test
    @DisplayName("The editor launches, changes nothing and exits non-zero: reported as Abandoned "
            + "naming the status, never as Unchanged - the comparison is not consulted")
    void editorExitingNonZeroWithoutChangingTheFileIsAbandoned() throws Exception {
        try (Terminal terminal = dumbTerminal()) {
            // "false" ignores its own argument (the temp file path) and exits 1, changing nothing.
            // A fall-through to a later candidate would answer Unchanged here, which is exactly
            // the failure this case exists to catch.
            TerminalEditorInvoker invoker = new TerminalEditorInvoker(terminal, name -> null, List.of("false"));

            EditResult result = invoker.invoke("rule \"draft\" when then end");

            assertThat(result).isInstanceOfSatisfying(EditResult.Abandoned.class,
                    abandoned -> assertThat(abandoned.exitStatus()).isEqualTo(1));
        }
    }

    @Test
    @DisplayName("The editor changes the file and then exits non-zero: still Abandoned, and the "
            + "changed text is unreachable - a deliberate :cq is not a save")
    void editorThatChangesTheFileAndExitsNonZeroIsAbandoned() throws Exception {
        Path savedContent = tempDir.resolve("saved-then-rejected.drl");
        Files.writeString(savedContent, "rule \"fixed\" when then end");

        try (Terminal terminal = dumbTerminal()) {
            // The temp file path is appended as the command's last argument, so under "sh -c"
            // it is $0: the script writes over the file the invoker handed it, then exits 3.
            // The fallback seam takes a List and is therefore not subject to $EDITOR's own
            // whitespace split, which would tear this script apart.
            TerminalEditorInvoker invoker = new TerminalEditorInvoker(terminal, name -> null,
                    List.of("sh", "-c", "cp " + savedContent + " \"$0\"; exit 3"));

            EditResult result = invoker.invoke("rule \"draft\" when then end");

            assertThat(result).isInstanceOfSatisfying(EditResult.Abandoned.class,
                    abandoned -> assertThat(abandoned.exitStatus()).isEqualTo(3));
        }
    }
}
