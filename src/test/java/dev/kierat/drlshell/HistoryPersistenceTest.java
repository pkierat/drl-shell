package dev.kierat.drlshell;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import org.assertj.core.api.SoftAssertions;
import org.jline.reader.LineReader;
import org.jline.reader.LineReaderBuilder;
import org.jline.terminal.Terminal;
import org.jline.terminal.TerminalBuilder;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code US-34}: {@link HistoryPersistence}'s own resolution logic (task T1, no filesystem, no
 * JLine) and its real file behaviour (task T2, a real temp file and a real, dumb-terminal
 * {@link LineReader} - the same rig {@code InteractiveDriverTest} already uses).
 */
class HistoryPersistenceTest {

    @Nested
    @DisplayName("resolve(): location and disable logic, pure - no filesystem touched")
    class Resolution {

        private final Path home = Path.of("/home/example");

        @Test
        @DisplayName("with neither variable set, the location defaults under the given home directory")
        void defaultsUnderHomeDirectory() {
            HistoryPersistence persistence = HistoryPersistence.resolve(Map.<String, String>of()::get, home);
            assertThat(persistence.isEnabled()).isTrue();
            assertThat(persistence.file()).isEqualTo(home.resolve(".drlshell-history"));
        }

        @Test
        @DisplayName("DRLSHELL_HISTORY_FILE overrides the location")
        void envVarOverridesLocation() {
            Path override = Path.of("/custom/history-file");
            HistoryPersistence persistence = HistoryPersistence.resolve(
                    Map.of(HistoryPersistence.ENV_FILE, override.toString())::get, home);
            assertThat(persistence.file()).isEqualTo(override);
        }

        @Test
        @DisplayName("a blank DRLSHELL_HISTORY_FILE falls back to the default rather than disabling")
        void blankOverrideFallsBackToDefault() {
            HistoryPersistence persistence = HistoryPersistence.resolve(
                    Map.of(HistoryPersistence.ENV_FILE, "   ")::get, home);
            assertThat(persistence.file()).isEqualTo(home.resolve(".drlshell-history"));
        }

        @Test
        @DisplayName("DRLSHELL_NO_HISTORY disables persistence regardless of its own value, "
                + "the same presence-only test NO_COLOR already uses")
        void noHistoryVariableDisablesRegardlessOfValue() {
            HistoryPersistence persistence = HistoryPersistence.resolve(
                    Map.of(HistoryPersistence.ENV_DISABLE, "")::get, home);
            assertThat(persistence.isEnabled()).isFalse();
            assertThat(persistence.file()).isNull();
        }

        @Test
        @DisplayName("DRLSHELL_NO_HISTORY wins even if a location override is also set")
        void disableWinsOverLocationOverride() {
            HistoryPersistence persistence = HistoryPersistence.resolve(
                    Map.of(HistoryPersistence.ENV_FILE, "/custom/history-file",
                            HistoryPersistence.ENV_DISABLE, "1")::get,
                    home);
            assertThat(persistence.isEnabled()).isFalse();
        }
    }

    @Nested
    @DisplayName("File behaviour: a real temp file, a real dumb-terminal LineReader")
    class Persistence {

        @TempDir
        Path tempDir;

        private LineReader buildReader(SessionHistory history, HistoryPersistence persistence) throws Exception {
            Terminal terminal = TerminalBuilder.builder()
                    .streams(new ByteArrayInputStream(new byte[0]), new ByteArrayOutputStream())
                    .system(false)
                    .dumb(true)
                    .build();
            LineReaderBuilder builder = LineReaderBuilder.builder().terminal(terminal).history(history);
            persistence.configure(builder);
            return builder.build();
        }

        @Test
        @DisplayName("Restore on start: entries recorded and saved in one session are reachable "
                + "through JLine's own history in a fresh session against the same file")
        void reloadsAcrossSessions() throws Exception {
            Path file = tempDir.resolve("history");
            HistoryPersistence persistence = HistoryPersistence.withCap(file, 1000);

            SessionHistory first = new SessionHistory();
            LineReader firstReader = buildReader(first, persistence);
            ByteArrayOutputStream firstErr = new ByteArrayOutputStream();
            assertThat(persistence.attachAndVerify(first, firstReader, new PrintWriter(firstErr))).isTrue();
            first.record("declare Person name : String end");
            first.record("/insert Person(name = \"Ann\")");
            persistence.saveOnExit(first);

            SessionHistory second = new SessionHistory();
            LineReader secondReader = buildReader(second, persistence);
            persistence.attachAndVerify(second, secondReader, new PrintWriter(new ByteArrayOutputStream()));

            assertThat(second.size()).isEqualTo(2);
            assertThat(second.get(second.first())).isEqualTo("declare Person name : String end");
            assertThat(second.get(second.first() + 1)).isEqualTo("/insert Person(name = \"Ann\")");
        }

        @Test
        @DisplayName("Persist on exit: the file on disk contains what was recorded, not just memory")
        void persistsToDiskOnSave() throws Exception {
            Path file = tempDir.resolve("history");
            HistoryPersistence persistence = HistoryPersistence.withCap(file, 1000);
            SessionHistory history = new SessionHistory();
            LineReader reader = buildReader(history, persistence);
            persistence.attachAndVerify(history, reader, new PrintWriter(new ByteArrayOutputStream()));
            history.record("/facts");
            persistence.saveOnExit(history);

            assertThat(Files.readString(file, StandardCharsets.UTF_8)).contains("/facts");
        }

        @Test
        @DisplayName("Bounded: capped at the configured number of entries, oldest dropped first")
        void inMemoryCapDropsOldestFirst() throws Exception {
            Path file = tempDir.resolve("history");
            HistoryPersistence persistence = HistoryPersistence.withCap(file, 3);
            SessionHistory history = new SessionHistory();
            LineReader reader = buildReader(history, persistence);
            persistence.attachAndVerify(history, reader, new PrintWriter(new ByteArrayOutputStream()));

            for (int i = 1; i <= 5; i++) {
                history.record("cmd" + i);
            }

            SoftAssertions softly = new SoftAssertions();
            softly.assertThat(history.size()).as("capped at 3, not 5").isEqualTo(3);
            softly.assertThat(history.get(history.first())).isEqualTo("cmd3");
            softly.assertThat(history.get(history.first() + 1)).isEqualTo("cmd4");
            softly.assertThat(history.get(history.first() + 2)).isEqualTo("cmd5");
            softly.assertAll();
        }

        @Test
        @DisplayName("Unwritable history file: the shell warns once at startup and reports the "
                + "session should keep running with in-memory history only")
        void unwritableLocationWarnsOnceAndDegradesGracefully() throws Exception {
            Path blocker = tempDir.resolve("not-a-directory");
            Files.writeString(blocker, "a plain file, not a directory");
            Path unwritable = blocker.resolve("history");
            HistoryPersistence persistence = HistoryPersistence.withCap(unwritable, 1000);
            SessionHistory history = new SessionHistory();
            LineReader reader = buildReader(history, persistence);

            ByteArrayOutputStream captured = new ByteArrayOutputStream();
            boolean viable = persistence.attachAndVerify(history, reader, new PrintWriter(captured));

            assertThat(viable).as("not viable - the session must not try to save again on exit").isFalse();
            assertThat(captured.toString(StandardCharsets.UTF_8))
                    .as("one warning, naming the unwritable path")
                    .containsOnlyOnce("Warning:")
                    .contains(unwritable.toString());

            // The session itself is unaffected: recording still works, purely in memory.
            history.record("/exit");
            assertThat(history.size()).isEqualTo(1);
        }

        @Test
        @DisplayName("Disabled: DRLSHELL_NO_HISTORY means no file is ever touched")
        void disabledPersistenceNeverConfiguresOrTouchesAFile() throws Exception {
            Path file = tempDir.resolve("history");
            HistoryPersistence persistence = HistoryPersistence.resolve(
                    Map.of(HistoryPersistence.ENV_DISABLE, "1")::get, tempDir);
            SessionHistory history = new SessionHistory();
            LineReader reader = buildReader(history, persistence);
            boolean viable = persistence.attachAndVerify(history, reader, new PrintWriter(new ByteArrayOutputStream()));
            history.record("/exit");
            persistence.saveOnExit(history);

            assertThat(viable).isFalse();
            assertThat(Files.exists(file)).as("disabled - nothing written").isFalse();
            assertThat(history.size()).as("still recorded in memory for this session's own Up/Down").isEqualTo(1);
        }
    }
}
