package dev.kierat.drlshell;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.jline.reader.Candidate;
import org.jline.reader.LineReader;
import org.jline.reader.LineReaderBuilder;
import org.jline.reader.ParsedLine;
import org.jline.reader.impl.DefaultParser;
import org.jline.terminal.Terminal;
import org.jline.terminal.TerminalBuilder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@code T-7}: session-name completion, above {@link ShellCompleter}. Same direct-call
 * technique {@code TabCompletionSteps} uses for {@link ShellCompleter}
 * itself: a real, streams-backed {@link Terminal}/{@link LineReader} pair {@code
 * org.jline.builtins.Completers.FileNameCompleter} dereferences, never used to read a line.
 */
class SessionAwareCompleterTest {

    private Terminal terminal;
    private LineReader reader;

    @BeforeEach
    void setUp() throws Exception {
        terminal = TerminalBuilder.builder()
                .streams(new ByteArrayInputStream(new byte[0]), new ByteArrayOutputStream())
                .system(false)
                .dumb(true)
                .build();
        reader = LineReaderBuilder.builder().terminal(terminal).build();
    }

    @AfterEach
    void tearDown() throws Exception {
        terminal.close();
    }

    private static SessionRegistry newRegistry() {
        return new SessionRegistry(() -> SessionRouter.SUBCOMMAND_NAMES);
    }

    private List<Candidate> complete(SessionAwareCompleter completer, String typedSoFar) {
        ParsedLine parsedLine = new DefaultParser().parse(typedSoFar, typedSoFar.length());
        List<Candidate> candidates = new ArrayList<>();
        completer.complete(reader, parsedLine, candidates);
        return candidates;
    }

    @Test
    @DisplayName("/session <TAB> offers every subcommand name and every live id/alias")
    void sessionCommandOffersSubcommandsAndLiveSessions() {
        try (SessionRegistry registry = newRegistry()) {
            SessionAwareCompleter completer = new SessionAwareCompleter(registry);

            List<String> values = complete(completer, "/session ").stream().map(Candidate::value).toList();

            assertThat(values).contains("new", "close", "rename", "list", "1", "local");
        }
    }

    @Test
    @DisplayName("/session ne<TAB> filters to matching candidates only")
    void sessionCommandFiltersByTypedPrefix() {
        try (SessionRegistry registry = newRegistry()) {
            SessionAwareCompleter completer = new SessionAwareCompleter(registry);

            List<String> values = complete(completer, "/session ne").stream().map(Candidate::value).toList();

            assertThat(values).containsExactly("new");
        }
    }

    @Test
    @DisplayName("--session <TAB> after a command name offers every live id/alias")
    void sessionFlagOffersLiveSessions() {
        try (SessionRegistry registry = newRegistry()) {
            registry.create("api");

            SessionAwareCompleter completer = new SessionAwareCompleter(registry);
            List<String> values = complete(completer, "/facts --session ").stream().map(Candidate::value).toList();

            assertThat(values).contains("1", "local", "2", "api");
        }
    }

    @Test
    @DisplayName("an addressed command still completes its own arguments, read through to the "
            + "addressed session, not the current one")
    void addressedCommandCompletesItsOwnArgumentsFromTheAddressedSession() {
        try (SessionRegistry registry = newRegistry()) {
            SessionId api = ((SessionRegistry.CreateResult.Created) registry.create("api")).id();
            registry.shellOf(api).orElseThrow().execute("declare Order\n    total : double\nend");

            SessionAwareCompleter completer = new SessionAwareCompleter(registry);
            List<String> values = complete(completer, "/facts --session api Ord")
                    .stream().map(Candidate::value).toList();

            assertThat(values).contains("Order");
            // "local" (current) never declared Order - proves the read went to "api", not local.
            assertThat(registry.currentShell().ruleBaseInspector().types()).isEmpty();
        }
    }

    @Test
    @DisplayName("an address that resolves nowhere completes nothing, rather than falling back "
            + "to the current session")
    void unresolvedAddressCompletesNothing() {
        try (SessionRegistry registry = newRegistry()) {
            SessionAwareCompleter completer = new SessionAwareCompleter(registry);

            List<Candidate> candidates = complete(completer, "/facts --session nosuch Ord");

            assertThat(candidates).isEmpty();
        }
    }

    @Test
    @DisplayName("US-63 fifth scenario: --session is offered after a SESSION-scoped command's own '--'")
    void sessionFlagOfferedAfterSessionScopedCommand() {
        try (SessionRegistry registry = newRegistry()) {
            SessionAwareCompleter completer = new SessionAwareCompleter(registry);

            List<String> values = complete(completer, "/facts --").stream().map(Candidate::value).toList();

            assertThat(values).contains("--session");
        }
    }

    @Test
    @DisplayName("US-63 fifth scenario: --session is not offered after a SHELL-scoped command's own '--'")
    void sessionFlagNotOfferedAfterShellScopedCommand() {
        try (SessionRegistry registry = newRegistry()) {
            SessionAwareCompleter completer = new SessionAwareCompleter(registry);

            List<String> values = complete(completer, "/history --").stream().map(Candidate::value).toList();

            assertThat(values).doesNotContain("--session");
        }
    }

    @Test
    @DisplayName("completion never mutates any session, addressed or current")
    void completionNeverMutatesAnySession() {
        try (SessionRegistry registry = newRegistry()) {
            SessionId api = ((SessionRegistry.CreateResult.Created) registry.create("api")).id();
            SessionAwareCompleter completer = new SessionAwareCompleter(registry);

            complete(completer, "/facts --session api Ord");

            assertThat(registry.shellOf(api).orElseThrow().ruleBase().session().getFactCount()).isZero();
            assertThat(registry.currentShell().ruleBase().session().getFactCount()).isZero();
        }
    }
}
