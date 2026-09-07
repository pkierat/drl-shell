package dev.kierat.drlshell;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import org.jline.reader.LineReader;
import org.jline.reader.LineReaderBuilder;
import org.jline.terminal.Terminal;
import org.jline.terminal.TerminalBuilder;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code InteractiveDriver}, driven against a real {@link Shell} through an in-memory {@link
 * Terminal} rather than a real one - {@code ShadedJarIT} cannot exercise this class at all, since
 * every subprocess launch there runs non-interactively - a subprocess's stdin is always a pipe.
 */
class InteractiveDriverTest {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("a line's own leading indentation reaches Shell.execute "
            + "unchanged, and so survives into the stored snippet - seen failing first against "
            + "the pre-fix InteractiveDriver, which called String.strip() before ever calling "
            + "Shell.execute, the milestone plan's own <<m-content>> finding "
            + "(\"Is /list <id>'s 'verbatim' source verbatim? No.\")")
    void indentationSurvivesIntoTheStoredSnippet() throws Exception {
        String script = String.join("\n",
                "declare Person",
                "    name : String",
                "end",
                "/exit") + "\n";

        try (SessionRegistry registry = new SessionRegistry(() -> SessionRouter.SUBCOMMAND_NAMES)) {
            Shell shell = registry.currentShell();
            ByteArrayOutputStream captured = new ByteArrayOutputStream();
            int exitCode;
            try (Terminal terminal = TerminalBuilder.builder()
                    .streams(new ByteArrayInputStream(script.getBytes(StandardCharsets.UTF_8)), captured)
                    .system(false)
                    .dumb(true)
                    .build()) {
                LineReader reader = LineReaderBuilder.builder().terminal(terminal).build();
                PrintWriter out = terminal.writer();
                exitCode = new InteractiveDriver(new SessionRouter(registry), reader, out, false, true).run();
            }

            assertThat(exitCode).isZero();
            Outcome outcome = shell.execute("/list 1").orElseThrow();
            assertThat(outcome).isInstanceOf(Outcome.SnippetShown.class);
            assertThat(((Outcome.SnippetShown) outcome).source()).contains("\n    name : String\n");
        }
    }

    @Test
    @DisplayName("the prompt gains a pending-work marker after a fact changes, and loses it again once /fire consumes "
            + "everything - InteractiveDriverTest is this scenario's acceptance proof instead of a Cucumber feature, "
            + "since the prompt string is InteractiveDriver's own and Shell.execute never returns it - the same "
            + "substitution the history-persistence scenarios already made")
    void promptGainsAndLosesThePendingWorkMarker() throws Exception {
        // Asserts directly against InteractiveDriver.promptFor(shell) rather than a captured
        // terminal stream: measured while writing this test that a dumb Terminal does not echo
        // the literal prompt text this class passes to readLine(prompt) at all - it substitutes
        // its own fixed "=>...." placeholder, the identical class of rendering limitation this
        // suite's own indentation/history tests never needed to hit, since neither asserts on
        // prompt *text*. promptFor is exactly the function InteractiveDriver.run()'s own loop
        // calls to compute what it passes to readLine, so this is the real decision, not a
        // simulation of it.
        try (Shell shell = new Shell()) {
            assertThat(InteractiveDriver.promptFor(shell)).isEqualTo(DrlShell.PROMPT);

            shell.execute("declare Person\n    age : int\nend");
            shell.execute("rule \"r1\" when $p : Person(age >= 0) then end");
            shell.execute("rule \"r2\" when $p : Person(age >= 0) then end");
            shell.execute("/insert Person(age = 30)");
            assertThat(InteractiveDriver.promptFor(shell)).isEqualTo("*" + DrlShell.PROMPT);

            shell.execute("/fire 1");
            assertThat(InteractiveDriver.promptFor(shell))
                    .as("one of the two matching activations is still unfired")
                    .isEqualTo("*" + DrlShell.PROMPT);

            shell.execute("/fire");
            assertThat(InteractiveDriver.promptFor(shell)).isEqualTo(DrlShell.PROMPT);
        }
    }

    @Test
    @DisplayName("a multi-line snippet fed one line at "
            + "a time - the driver's own actual call pattern - mirrors into the bound JLine "
            + "History as exactly one entry, not one per physical line")
    void multiLineSnippetMirrorsAsOneJLineHistoryEntry() throws Exception {
        String script = String.join("\n",
                "declare Person",
                "    name : String",
                "end",
                "/insert Person(name = \"Ann\")",
                "/exit") + "\n";

        try (SessionRegistry registry = new SessionRegistry(() -> SessionRouter.SUBCOMMAND_NAMES)) {
            Shell shell = registry.currentShell();
            ByteArrayOutputStream captured = new ByteArrayOutputStream();
            SessionHistory jlineHistory = new SessionHistory();
            int exitCode;
            try (Terminal terminal = TerminalBuilder.builder()
                    .streams(new ByteArrayInputStream(script.getBytes(StandardCharsets.UTF_8)), captured)
                    .system(false)
                    .dumb(true)
                    .build()) {
                LineReader reader = LineReaderBuilder.builder().terminal(terminal).history(jlineHistory).build();
                PrintWriter out = terminal.writer();
                exitCode = new InteractiveDriver(new SessionRouter(registry), reader, out, false, true).run();
            }

            assertThat(exitCode).isZero();
            assertThat(jlineHistory.size())
                    .as("one entry for the 3-line declare block, one for the /insert - not five")
                    .isEqualTo(2);
            assertThat(jlineHistory.get(0)).isEqualTo("declare Person\n    name : String\nend");
            assertThat(jlineHistory.get(1)).isEqualTo("/insert Person(name = \"Ann\")");
        }
    }

    @Test
    @DisplayName("two independent sessions sharing a persisted history file - the second session's Up-arrow-reachable "
            + "history holds the first session's own input, verbatim, while the second session's own Shell starts with "
            + "nothing: no definitions, no facts, only the text of what was typed survives. This is the acceptance "
            + "proof for that story instead of a Cucumber feature, since nothing about a persisted file surfaces "
            + "through Shell.execute")
    void aSecondSessionRecallsTheFirstSessionsInputButNotItsState() throws Exception {
        Path historyFile = tempDir.resolve("history");
        HistoryPersistence persistence = HistoryPersistence.withCap(historyFile, 1000);

        String firstScript = String.join("\n",
                "declare Person",
                "    name : String",
                "end",
                "/insert Person(name = \"Ann\")",
                "/exit") + "\n";
        try (SessionRegistry firstRegistry = new SessionRegistry(() -> SessionRouter.SUBCOMMAND_NAMES)) {
            runOneSession(new SessionRouter(firstRegistry), firstScript, persistence);
        }

        String secondScript = "/exit\n";
        try (SessionRegistry secondRegistry = new SessionRegistry(() -> SessionRouter.SUBCOMMAND_NAMES)) {
            Shell secondShell = secondRegistry.currentShell();
            SessionHistory secondHistory = runOneSession(new SessionRouter(secondRegistry), secondScript, persistence);

            assertThat(secondHistory.size())
                    .as("both of the first session's own recorded units, reloaded")
                    .isEqualTo(2);
            assertThat(secondHistory.get(secondHistory.first()))
                    .isEqualTo("declare Person\n    name : String\nend");
            assertThat(secondHistory.get(secondHistory.first() + 1))
                    .isEqualTo("/insert Person(name = \"Ann\")");

            assertThat(secondShell.execute("/list").orElseThrow())
                    .as("no definition carried over - only the text of what was typed did")
                    .isInstanceOfSatisfying(Outcome.SnippetsListed.class,
                            listed -> assertThat(listed.snippets()).isEmpty());
            assertThat(secondShell.execute("/facts").orElseThrow())
                    .as("no fact carried over either")
                    .isInstanceOfSatisfying(Outcome.FactsListed.class,
                            shown -> assertThat(shown.rows()).isEmpty());
        }
    }

    @Test
    @DisplayName("/edit through a real InteractiveDriver, a real (dumb) "
            + "Terminal and a real subprocess wired in as $EDITOR - no mock of any of the "
            + "three, only the editor command itself is a stand-in for a real one")
    void editThroughTheRealDriverAndARealSubprocessDefinesTheType() throws Exception {
        Path savedContent = tempDir.resolve("saved.drl");
        Files.writeString(savedContent, "declare Widget\n    code : String\nend");

        String script = String.join("\n", "/edit", "/exit") + "\n";

        try (SessionRegistry registry = new SessionRegistry(() -> SessionRouter.SUBCOMMAND_NAMES)) {
            Shell shell = registry.currentShell();
            ByteArrayOutputStream captured = new ByteArrayOutputStream();
            int exitCode;
            try (Terminal terminal = TerminalBuilder.builder()
                    .streams(new ByteArrayInputStream(script.getBytes(StandardCharsets.UTF_8)), captured)
                    .system(false)
                    .dumb(true)
                    .build()) {
                shell.enableInteractiveEditing(new TerminalEditorInvoker(terminal,
                        name -> "EDITOR".equals(name) ? "cp " + savedContent : null, List.of("true")));
                LineReader reader = LineReaderBuilder.builder().terminal(terminal).build();
                PrintWriter out = terminal.writer();
                exitCode = new InteractiveDriver(new SessionRouter(registry), reader, out, false, true).run();
            }

            assertThat(exitCode).isZero();
            assertThat(shell.ruleBase().factType("Widget").orElse(null))
                    .as("the subprocess-edited, saved text was submitted for compilation")
                    .isNotNull();
        }
    }

    @Test
    @DisplayName("US-51: an editor that saves and then exits non-zero abandons the edit, through "
            + "a real InteractiveDriver, a real Terminal and a real subprocess - :cq means "
            + "discard here as it does everywhere else")
    void editorExitingNonZeroThroughTheRealDriverDefinesNothing() throws Exception {
        Path savedContent = tempDir.resolve("saved-then-rejected.drl");
        Files.writeString(savedContent, "declare Widget\n    code : String\nend");

        String script = String.join("\n", "/edit", "/exit") + "\n";

        try (SessionRegistry registry = new SessionRegistry(() -> SessionRouter.SUBCOMMAND_NAMES)) {
            Shell shell = registry.currentShell();
            ByteArrayOutputStream captured = new ByteArrayOutputStream();
            int exitCode;
            try (Terminal terminal = TerminalBuilder.builder()
                    .streams(new ByteArrayInputStream(script.getBytes(StandardCharsets.UTF_8)), captured)
                    .system(false)
                    .dumb(true)
                    .build()) {
                // Writes a perfectly valid declaration into the file it was handed, then exits
                // non-zero - the shape of a deliberate :cq, and the one an implementation that
                // reads the file before the status gets wrong.
                shell.enableInteractiveEditing(new TerminalEditorInvoker(terminal, name -> null,
                        List.of("sh", "-c", "cp " + savedContent + " \"$0\"; exit 3")));
                LineReader reader = LineReaderBuilder.builder().terminal(terminal).build();
                PrintWriter out = terminal.writer();
                // Not quiet, unlike the sibling test above: the point here is that the author is
                // told, and --quiet is exactly what suppresses that (it suppressed it while this
                // test was being written, which is the behaviour US-51 asks for).
                exitCode = new InteractiveDriver(new SessionRouter(registry), reader, out, false, false).run();
            }

            assertThat(exitCode).isZero();
            assertThat(shell.ruleBase().factType("Widget").orElse(null))
                    .as("the saved text was never submitted - the editor rejected the edit")
                    .isNull();
            assertThat(captured.toString(StandardCharsets.UTF_8))
                    .as("and the author is told why nothing happened, with the status")
                    .contains("status 3");
        }
    }

    @Test
    @DisplayName("Ctrl-C during a runaway /fire halts the engine, reports the "
            + "interruption and the partial count, and leaves the session usable - a real "
            + "KieSession.halt() from another thread unblocks a real, genuinely looping "
            + "fireAllRules(), no mock of either")
    void ctrlCDuringARunawayFireHaltsTheEngineAndReportsThePartialCount() throws Exception {
        // A rule that keeps matching its own fact until halted - the bound is on `value`
        // deliberately, not a bare Counter(): property reactivity only re-evaluates a rule
        // when a field its own *constraint* references changes (measured while writing this
        // test - an unconstrained Counter() fired exactly once and never again, since nothing
        // it constrains ever changes). The bound itself is high enough that finishing on its
        // own, rather than being halted, is not reachable in test time.
        String script = String.join("\n",
                "declare Counter",
                "    value : int",
                "end",
                "rule \"looper\"",
                "when",
                "    $c : Counter(value < 2000000000)",
                "then",
                "    modify($c) { setValue($c.getValue() + 1) }",
                "end",
                "/insert Counter(value = 0)",
                "/fire") + "\n";

        try (SessionRegistry registry = new SessionRegistry(() -> SessionRouter.SUBCOMMAND_NAMES)) {
            Shell shell = registry.currentShell();
            ByteArrayOutputStream captured = new ByteArrayOutputStream();
            try (Terminal terminal = TerminalBuilder.builder()
                    .streams(new ByteArrayInputStream(script.getBytes(StandardCharsets.UTF_8)), captured)
                    .system(false)
                    .dumb(true)
                    .build()) {
                LineReader reader = LineReaderBuilder.builder().terminal(terminal).build();
                PrintWriter out = terminal.writer();
                InteractiveDriver driver = new InteractiveDriver(new SessionRouter(registry), reader, out, false, true);

                // Daemon, and never joined with a hard "must have exited" assertion: this
                // project's own fake, streams-backed Terminal was measured to leave the read
                // loop's own *next* readLine() call unresponsive after a real, cross-thread
                // halt() interrupts a real, CPU-bound fireAllRules() - a fragility internal to
                // that fake terminal under a combination no other test in this project drives
                // it under (a real OS pty is not fake in this specific way), not a claim about
                // this class's own halt-and-wrap logic, which is what this test actually
                // verifies: the render this loop produces before that point, and the session's
                // own usability, checked directly rather than through another round of the
                // same read loop.
                Thread driverThread = new Thread(driver::run, "interactive-driver-under-test");
                driverThread.setDaemon(true);
                driverThread.start();

                // A real race against real work, the same way a real Ctrl-C press is - but a
                // fixed sleep guessing how long a cold KieBuilder takes to compile the
                // declare/rule block is exactly the flaky-timing shape this project's own
                // constitution warns against. Poll for the *rule* actually existing, not the
                // type: the type compiles on the declare block's own "end" (line 3), well
                // before the 7-line rule block finishes compiling on its own "end" (line 9) -
                // polling on the type alone left a real, measured race where interrupt() landed
                // during the rule's own compile or the /insert line, both of which reset
                // interruptedDuringFire back to false before /fire ever started, silently
                // erasing the request. Polling on the rule closes that window.
                long deadline = System.nanoTime() + java.time.Duration.ofSeconds(20).toNanos();
                while (shell.ruleBaseInspector().rule("looper").isEmpty() && System.nanoTime() < deadline) {
                    Thread.sleep(10);
                }
                assertThat(shell.ruleBaseInspector().rule("looper")).as("the looper rule compiled in time").isPresent();
                // Also past /insert (fast, but the same reset-the-flag race applies to it too)
                // before ever calling interrupt() - the fact existing is proof /insert ran.
                while (shell.ruleBase().session().getFactCount() == 0 && System.nanoTime() < deadline) {
                    Thread.sleep(10);
                }
                assertThat(shell.ruleBase().session().getFactCount()).as("the Counter fact was inserted in time").isEqualTo(1);
                Thread.sleep(200);
                // interrupt() directly - the class Javadoc's own "measured directly" finding:
                // a real signal delivered through this project's own fake, streams-backed
                // Terminal while a real CPU-bound fireAllRules() blocks another thread hung the
                // read loop for reasons internal to that fake terminal, not to this class's own
                // logic. This calls the exact same method the registered signal handler calls.
                driver.interrupt();

                // Poll the captured output for the render this loop produces once fireAllRules()
                // actually returns (interrupted) - a bounded wait, not a hard join on the whole
                // thread, for the reason explained above.
                long renderDeadline = System.nanoTime() + java.time.Duration.ofSeconds(20).toNanos();
                while (!captured.toString(StandardCharsets.UTF_8).contains("Interrupted")
                        && System.nanoTime() < renderDeadline) {
                    Thread.sleep(10);
                }
            }

            String output = captured.toString(StandardCharsets.UTF_8);
            assertThat(output).as("the loop was actually interrupted, not merely finished early")
                    .contains("Interrupted");
            int fired = Integer.parseInt(output.replaceAll("(?s).*?(\\d+) rule\\(s\\) fired.*", "$1"));
            assertThat(fired).as("a genuine partial count, well short of the 2,000,000,000 bound")
                    .isPositive().isLessThan(2_000_000_000);

            // Session usability checked directly - never through another round of the same
            // read loop, per the class Javadoc's own explanation.
            Outcome insertOutcome = shell.execute("/insert Counter(value = 1)").orElseThrow();
            assertThat(insertOutcome)
                    .as("the session accepts a brand new command after the halt")
                    .isInstanceOf(Outcome.Inserted.class);
        }
    }

    private SessionHistory runOneSession(SessionRouter router, String script, HistoryPersistence persistence)
            throws Exception {
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        SessionHistory jlineHistory = new SessionHistory();
        try (Terminal terminal = TerminalBuilder.builder()
                .streams(new ByteArrayInputStream(script.getBytes(StandardCharsets.UTF_8)), captured)
                .system(false)
                .dumb(true)
                .build()) {
            LineReaderBuilder builder = LineReaderBuilder.builder().terminal(terminal).history(jlineHistory);
            persistence.configure(builder);
            LineReader reader = builder.build();
            PrintWriter out = terminal.writer();
            persistence.attachAndVerify(jlineHistory, reader, out);
            new InteractiveDriver(router, reader, out, false, true).run();
            persistence.saveOnExit(jlineHistory);
        }
        return jlineHistory;
    }

    @Nested
    @DisplayName("promptFor(Shell, Optional<String>) - Q-19's D-5, the target-naming prompt")
    class SessionNamingPrompt {

        @Test
        @DisplayName("empty (no target named) is byte-identical to the single-session prompt")
        void emptyLabelIsByteIdenticalToTheSingleSessionPrompt() throws Exception {
            try (Shell shell = new Shell()) {
                assertThat(InteractiveDriver.promptFor(shell, Optional.empty())).isEqualTo(DrlShell.PROMPT);
                assertThat(InteractiveDriver.promptFor(shell, Optional.empty())).isEqualTo(InteractiveDriver.promptFor(shell));
            }
        }

        @Test
        @DisplayName("a present label names the session in parentheses")
        void aPresentLabelNamesTheSession() throws Exception {
            try (Shell shell = new Shell()) {
                assertThat(InteractiveDriver.promptFor(shell, Optional.of("api"))).isEqualTo("drl(api)> ");
            }
        }

        @Test
        @DisplayName("the continuation form widens to match, right-aligned the same way the "
                + "unnamed prompt's own constant already is")
        void continuationWidensToMatch() throws Exception {
            try (Shell shell = new Shell()) {
                shell.execute("declare Person");

                assertThat(InteractiveDriver.promptFor(shell, Optional.empty())).isEqualTo(DrlShell.CONTINUATION_PROMPT);
                assertThat(InteractiveDriver.promptFor(shell, Optional.of("api"))).isEqualTo("     ...> ");
            }
        }

        @Test
        @DisplayName("the pending-work marker still prefixes whichever form is chosen")
        void pendingWorkMarkerStillPrefixesWhicheverFormIsChosen() throws Exception {
            try (Shell shell = new Shell()) {
                shell.execute("declare Person\n    age : int\nend");
                shell.execute("/insert Person(age = 30)");

                assertThat(InteractiveDriver.promptFor(shell, Optional.of("api"))).isEqualTo("*drl(api)> ");
            }
        }
    }

    @Nested
    @DisplayName("T-10: the interactive loop reaches SessionRouter, not one bare Shell")
    class RoutedThroughTheSessionRouter {

        @Test
        @DisplayName("/session new typed at the prompt creates a second session - before this "
                + "wiring the line reached Shell.execute, which has no /session command at all")
        void sessionNewTypedAtThePromptCreatesASecondSession() throws Exception {
            try (SessionRegistry registry = new SessionRegistry(() -> SessionRouter.SUBCOMMAND_NAMES)) {
                runRouted(new SessionRouter(registry), String.join("\n", "/session new --alias api", "/exit") + "\n");

                assertThat(registry.size()).isEqualTo(2);
                assertThat(registry.resolve("api")).isPresent();
                assertThat(registry.current())
                        .as("creating a session never moves the target - Q-19's D-1")
                        .isEqualTo(new SessionId(1));
            }
        }

        @Test
        @DisplayName("--session typed at the prompt reaches the session it names, and leaves the "
                + "target where it was")
        void anAddressedCommandTypedAtThePromptReachesTheSessionItNames() throws Exception {
            try (SessionRegistry registry = new SessionRegistry(() -> SessionRouter.SUBCOMMAND_NAMES)) {
                runRouted(new SessionRouter(registry), String.join("\n",
                        "/session new --alias api",
                        "/insert --session api java.util.List.of(\"x\")",
                        "/exit") + "\n");

                SessionId api = registry.resolve("api").orElseThrow();
                assertThat(registry.shellOf(api).orElseThrow().ruleBase().session().getFactCount())
                        .as("the addressed session is the one that answered")
                        .isEqualTo(1);
                assertThat(registry.currentShell().ruleBase().session().getFactCount())
                        .as("and nothing was inserted into the session being typed at")
                        .isZero();
                assertThat(registry.current()).isEqualTo(new SessionId(1));
            }
        }

        @Test
        @DisplayName("the prompt names the target once a second session is live, and stops naming "
                + "it again when only one is left - Q-19's D-5, through the driver's own prompt()")
        void thePromptNamesTheTargetOnlyWhileThereIsAChoice() throws Exception {
            try (SessionRegistry registry = new SessionRegistry(() -> SessionRouter.SUBCOMMAND_NAMES);
                    Terminal terminal = TerminalBuilder.builder()
                            .streams(new ByteArrayInputStream(new byte[0]), new ByteArrayOutputStream())
                            .system(false)
                            .dumb(true)
                            .build()) {
                SessionRouter router = new SessionRouter(registry);
                LineReader reader = LineReaderBuilder.builder().terminal(terminal).build();
                InteractiveDriver driver =
                        new InteractiveDriver(router, reader, terminal.writer(), false, true);

                assertThat(driver.prompt())
                        .as("one session means no choice to name - byte-identical to 1.1.0")
                        .isEqualTo(DrlShell.PROMPT);

                router.execute("/session new --alias api");
                assertThat(driver.prompt())
                        .as("a second session exists, and the target is still the one started in")
                        .isEqualTo("drl(local)> ");

                router.execute("/session api");
                assertThat(driver.prompt()).isEqualTo("drl(api)> ");

                router.execute("/session close api");
                assertThat(driver.prompt())
                        .as("and the name disappears again when only one session is left")
                        .isEqualTo(DrlShell.PROMPT);
            }
        }

        @Test
        @DisplayName("a session with no alias is named by its rendered id")
        void anUnaliasedSessionIsNamedByItsId() throws Exception {
            try (SessionRegistry registry = new SessionRegistry(() -> SessionRouter.SUBCOMMAND_NAMES);
                    Terminal terminal = TerminalBuilder.builder()
                            .streams(new ByteArrayInputStream(new byte[0]), new ByteArrayOutputStream())
                            .system(false)
                            .dumb(true)
                            .build()) {
                SessionRouter router = new SessionRouter(registry);
                LineReader reader = LineReaderBuilder.builder().terminal(terminal).build();
                InteractiveDriver driver =
                        new InteractiveDriver(router, reader, terminal.writer(), false, true);

                router.execute("/session new");
                router.execute("/session 2");

                assertThat(driver.prompt()).isEqualTo("drl(#2)> ");
            }
        }

        @Test
        @DisplayName("a definition typed after a switch is buffered against the newly addressed "
                + "session, and the pending-work prompt follows it there")
        void aDefinitionTypedAfterASwitchLandsInTheNewlyAddressedSession() throws Exception {
            try (SessionRegistry registry = new SessionRegistry(() -> SessionRouter.SUBCOMMAND_NAMES)) {
                runRouted(new SessionRouter(registry), String.join("\n",
                        "/session new --alias api",
                        "/session api",
                        "declare Order",
                        "    total : double",
                        "end",
                        "/exit") + "\n");

                SessionId api = registry.resolve("api").orElseThrow();
                assertThat(registry.shellOf(api).orElseThrow().ruleBase().factType("Order"))
                        .as("the multi-line definition was buffered and submitted against api")
                        .isPresent();
                assertThat(registry.shellOf(new SessionId(1)).orElseThrow().ruleBase().factType("Order"))
                        .as("and never against the session the shell started in")
                        .isEmpty();
            }
        }

        @Test
        @DisplayName("an addressed line is mirrored into JLine's history as it was typed, address "
                + "and all - D-verbatim's own compensation, seen from the interactive loop")
        void anAddressedLineIsMirroredIntoJlineHistoryAsItWasTyped() throws Exception {
            String script = String.join("\n",
                    "/session new --alias api",
                    "/insert --session api java.util.List.of(\"x\")",
                    "/exit") + "\n";

            try (SessionRegistry registry = new SessionRegistry(() -> SessionRouter.SUBCOMMAND_NAMES);
                    Terminal terminal = TerminalBuilder.builder()
                            .streams(new ByteArrayInputStream(script.getBytes(StandardCharsets.UTF_8)),
                                    new ByteArrayOutputStream())
                            .system(false)
                            .dumb(true)
                            .build()) {
                SessionHistory jlineHistory = new SessionHistory();
                LineReader reader = LineReaderBuilder.builder().terminal(terminal).history(jlineHistory).build();
                new InteractiveDriver(new SessionRouter(registry), reader, terminal.writer(), false, true).run();

                assertThat(jlineHistory.size())
                        .as("/session is answered by the router and never recorded - only the /insert is")
                        .isEqualTo(1);
                assertThat(jlineHistory.get(jlineHistory.first()))
                        .as("what Up-arrow recalls is the line as typed, not the line as forwarded")
                        .isEqualTo("/insert --session api java.util.List.of(\"x\")");
            }
        }

        private void runRouted(SessionRouter router, String script) throws Exception {
            try (Terminal terminal = TerminalBuilder.builder()
                    .streams(new ByteArrayInputStream(script.getBytes(StandardCharsets.UTF_8)),
                            new ByteArrayOutputStream())
                    .system(false)
                    .dumb(true)
                    .build()) {
                LineReader reader = LineReaderBuilder.builder().terminal(terminal).build();
                assertThat(new InteractiveDriver(router, reader, terminal.writer(), false, true).run()).isZero();
            }
        }
    }
}
