package dev.kierat.drlshell;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;

import org.jline.reader.Candidate;
import org.jline.reader.LineReader;
import org.jline.reader.LineReaderBuilder;
import org.jline.reader.ParsedLine;
import org.jline.reader.impl.DefaultParser;
import org.jline.terminal.Terminal;
import org.jline.terminal.TerminalBuilder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import dev.kierat.drlshell.spi.Engine;
import dev.kierat.drlshell.spi.FieldDescriptor;
import dev.kierat.drlshell.spi.TypeDescriptor;

/**
 * {@code T-11} of {@code docs/tasks/M18/us-42-us-43.adoc}, {@code US-33}/{@code US-42}:
 * completion against an attachment reads a cached snapshot, never the engine itself - proved
 * here against a fake {@link Engine} whose {@code types()} is deliberately slow, the identical
 * shape {@code tab-completion.feature}'s own "Completion never blocks" scenario already uses
 * locally.
 */
class AttachedCompletionTest {

    private static final long SLOW_MILLIS = 500;

    private static final class SlowEngine implements Engine {
        @Override public List<TypeDescriptor> types() {
            try {
                Thread.sleep(SLOW_MILLIS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return List.of(new TypeDescriptor("Person", List.of(
                    new FieldDescriptor("name", "String"), new FieldDescriptor("age", "int"))));
        }
    }

    private final Terminal terminal = buildDumbTerminal();
    private final LineReader reader = LineReaderBuilder.builder().terminal(terminal).build();

    private static Terminal buildDumbTerminal() {
        try {
            return TerminalBuilder.builder()
                    .streams(new ByteArrayInputStream(new byte[0]), new ByteArrayOutputStream())
                    .system(false)
                    .dumb(true)
                    .build();
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    @AfterEach
    void closeTerminal() throws Exception {
        terminal.close();
    }

    private static List<Candidate> complete(ShellCompleter completer, LineReader reader, String typedSoFar) {
        List<Candidate> candidates = new ArrayList<>();
        ParsedLine parsedLine = new DefaultParser().parse(typedSoFar, typedSoFar.length());
        completer.complete(reader, parsedLine, candidates);
        return candidates;
    }

    @Test
    void completionAgainstAnAttachmentReturnsPromptlyEvenWhenTypesIsSlow() {
        Shell shell = new Shell(new ShellContext(), new SlowEngine());
        try {
            // The one, explicit, one-time cost - exactly what SessionRouter.handleConnect pays
            // once at attach time, never what ShellCompleter itself triggers.
            shell.refreshCompletionSnapshot();
            ShellCompleter completer = new ShellCompleter(shell);

            long start = System.nanoTime();
            List<Candidate> candidates = complete(completer, reader, "/insert Pers");
            long elapsedMillis = (System.nanoTime() - start) / 1_000_000;

            assertThat(elapsedMillis)
                    .as("completion must never call the slow Engine.types() itself")
                    .isLessThan(SLOW_MILLIS);
            assertThat(candidates).extracting(Candidate::value).contains("Person");
        } finally {
            shell.close();
        }
    }

    @Test
    void fieldCompletionAgainstAnAttachmentReadsTheSameCachedSnapshot() {
        Shell shell = new Shell(new ShellContext(), new SlowEngine());
        try {
            shell.refreshCompletionSnapshot();
            ShellCompleter completer = new ShellCompleter(shell);

            List<Candidate> candidates = complete(completer, reader, "/insert Person(");

            assertThat(candidates).extracting(Candidate::displ).contains("name = ", "age = ");
        } finally {
            shell.close();
        }
    }

    @Test
    void withNoRefreshYetCompletionOffersNothingRatherThanCallingTheEngine() {
        Shell shell = new Shell(new ShellContext(), new SlowEngine());
        try {
            // No refreshCompletionSnapshot() call - the pre-attach-confirmation state, or a
            // connector this milestone's own fixture never wires up. Must still never call in.
            ShellCompleter completer = new ShellCompleter(shell);

            long start = System.nanoTime();
            List<Candidate> candidates = complete(completer, reader, "/insert Pers");
            long elapsedMillis = (System.nanoTime() - start) / 1_000_000;

            assertThat(elapsedMillis).isLessThan(SLOW_MILLIS);
            assertThat(candidates).isEmpty();
        } finally {
            shell.close();
        }
    }

    @Test
    @org.junit.jupiter.api.DisplayName("US-37: an attached session is offered no DRL - a definition is refused there")
    void anAttachedSessionIsOfferedNoDrl() {
        Shell shell = new Shell(new ShellContext(), new SlowEngine());
        try {
            shell.refreshCompletionSnapshot();
            ShellCompleter completer = new ShellCompleter(shell);

            assertThat(complete(completer, reader, "ru")).isEmpty();
            assertThat(complete(completer, reader, "de")).isEmpty();
        } finally {
            shell.close();
        }
    }
}
