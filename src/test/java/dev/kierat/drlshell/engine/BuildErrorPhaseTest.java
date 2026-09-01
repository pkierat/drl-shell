package dev.kierat.drlshell.engine;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.kie.api.builder.Message;
import org.kie.api.builder.Results;
import org.kie.api.definition.type.FactType;
import org.kie.api.runtime.KieSession;

/**
 * Pins which build phase reports which error (C-1, C-5), and that a snippet promoted with a
 * phase-two error can be compensated for (D-2).
 *
 * <p>This is the test that stands behind P-6. A clean {@code IncrementalResults} does not
 * mean a snippet compiled: one class of failure is reported only by
 * {@code updateToVersion}, after the version has already been promoted. If the compensating
 * rollback below ever stops working, the shell will install rules that silently never fire
 * and report them as defined - breaching P-6 and P-7 together.
 */
class BuildErrorPhaseTest {

    private static final String DECLARE_PERSON = """
            package shell;
            declare Person
                name : String
                age  : int
            end
            """;
    private static final String GLOBAL_ONLY = """
            package shell;
            global java.util.List fired;
            """;
    private static final String PREAMBLE = GLOBAL_ONLY;
    private static final String RULE_ADULT = PREAMBLE + """
            rule "adult"
            when $p : Person(age >= 18)
            then fired.add($p.getName());
            end
            """;

    /** A session with a declared type, a global in its own resource, one rule, and Ann in memory. */
    private Ready ready() {
        SessionFixture fixture = new SessionFixture();
        fixture.write("declare-person", DECLARE_PERSON)
                .write("globals", GLOBAL_ONLY)
                .write("rule-adult", RULE_ADULT);
        assertThat(fixture.buildAll()).isEmpty();

        KieSession session = fixture.newSession();
        List<String> fired = new ArrayList<>();
        session.setGlobal("fired", fired);
        FactType type = fixture.factType("Person");
        try {
            Object ann = type.newInstance();
            type.set(ann, "name", "Ann");
            type.set(ann, "age", 30);
            session.insert(ann);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        session.fireAllRules();
        assertThat(fired).containsExactly("Ann");
        fired.clear();
        return new Ready(fixture, fired);
    }

    private record Ready(SessionFixture fixture, List<String> fired) {}

    /** Which phase, if any, reported an error for a snippet. */
    private record Phases(boolean phaseOne, boolean phaseTwo, String firstMessage) {}

    private Phases install(SessionFixture fixture, String snippet, String drl) {
        fixture.write(snippet, drl);
        List<Message> phaseOne = new ArrayList<>();
        List<Message> phaseTwo = new ArrayList<>();
        SessionFixture.capturingConsole(() -> {
            phaseOne.addAll(fixture.incrementalBuild(snippet).getAddedMessages());
            if (phaseOne.isEmpty()) {
                Results results = fixture.promote();
                if (results != null) {
                    phaseTwo.addAll(results.getMessages(Message.Level.ERROR));
                }
            }
        });
        String first = !phaseOne.isEmpty() ? phaseOne.get(0).getText()
                : !phaseTwo.isEmpty() ? phaseTwo.get(0).getText() : null;
        return new Phases(!phaseOne.isEmpty(), !phaseTwo.isEmpty(), first);
    }

    @Nested
    @DisplayName("the incremental build catches ordinary mistakes")
    class PhaseOne {

        @Test
        @DisplayName("an unresolvable pattern type")
        void unresolvablePatternType() {
            Ready state = ready();
            try (SessionFixture fixture = state.fixture()) {
                Phases phases = install(fixture, "broken", """
                        package shell;
                        rule "broken"
                        when $p : Persn()
                        then end
                        """);
                assertThat(phases.phaseOne()).isTrue();
                assertThat(phases.firstMessage()).contains("Persn");
                assertThat(fixture.session().getFactCount()).isEqualTo(1);
            }
        }

        @Test
        @DisplayName("an unknown identifier in a consequence")
        void unknownIdentifierInConsequence() {
            Ready state = ready();
            try (SessionFixture fixture = state.fixture()) {
                Phases phases = install(fixture, "broken", PREAMBLE + """
                        rule "broken"
                        when $p : Person()
                        then nosuchthing.add(1);
                        end
                        """);
                assertThat(phases.phaseOne()).isTrue();
                assertThat(fixture.session().getFactCount()).isEqualTo(1);
            }
        }

        @Test
        @DisplayName("a Java type error in a consequence")
        void javaTypeErrorInConsequence() {
            Ready state = ready();
            try (SessionFixture fixture = state.fixture()) {
                Phases phases = install(fixture, "broken", PREAMBLE + """
                        rule "broken"
                        when $p : Person()
                        then int x = $p.getName();
                        end
                        """);
                assertThat(phases.phaseOne()).isTrue();
                assertThat(fixture.session().getFactCount()).isEqualTo(1);
            }
        }

        @Test
        @DisplayName("and a rejected snippet leaves the session exactly as it was (P-6)")
        void rejectionLeavesTheSessionAlone() {
            Ready state = ready();
            try (SessionFixture fixture = state.fixture()) {
                install(fixture, "broken", """
                        package shell;
                        rule "broken"
                        when $p : Persn()
                        then end
                        """);

                assertThat(fixture.session().getFactCount()).isEqualTo(1);
                assertThat(fixture.hasRule("adult")).isTrue();
                assertThat(fixture.hasRule("broken")).isFalse();
            }
        }
    }

    @Nested
    @DisplayName("one class of failure escapes to phase two")
    class PhaseTwo {

        private static final String RULE_USING_SIBLING_GLOBAL = """
                package shell;
                rule "sibling"
                when $p : Person(age >= 18)
                then fired.add("sibling:" + $p.getName());
                end
                """;

        @Test
        @DisplayName("C-1/C-5: a consequence using a global from a sibling resource builds "
                + "clean, installs, and never fires")
        void consequenceCannotSeeSiblingGlobal() {
            Ready state = ready();
            try (SessionFixture fixture = state.fixture()) {
                Phases phases = install(fixture, "sibling", RULE_USING_SIBLING_GLOBAL);

                assertThat(phases.phaseOne())
                        .as("C-5: the incremental build reports success")
                        .isFalse();
                assertThat(phases.phaseTwo())
                        .as("C-5: only updateToVersion reveals it, after promoting")
                        .isTrue();
                assertThat(phases.firstMessage()).contains("fired");

                assertThat(fixture.hasRule("sibling"))
                        .as("the broken rule is nonetheless in the KieBase")
                        .isTrue();
                fixture.session().fireAllRules();
                assertThat(state.fired())
                        .as("and contributes nothing, silently - which is why both channels "
                                + "must be checked")
                        .isEmpty();
            }
        }

        @Test
        @DisplayName("C-1: the same rule carrying the global in its own resource works")
        void preambleFixesIt() {
            Ready state = ready();
            try (SessionFixture fixture = state.fixture()) {
                Phases phases = install(fixture, "sibling",
                        PREAMBLE + RULE_USING_SIBLING_GLOBAL.substring(
                                RULE_USING_SIBLING_GLOBAL.indexOf("rule")));

                assertThat(phases.phaseOne()).isFalse();
                assertThat(phases.phaseTwo())
                        .as("D-3: this is what the generated preamble is for")
                        .isFalse();

                fixture.session().fireAllRules();
                assertThat(state.fired()).containsExactly("sibling:Ann");
            }
        }

        @Test
        @DisplayName("D-2: a snippet promoted with a phase-two error can be rolled back")
        void compensatingRollback() {
            Ready state = ready();
            try (SessionFixture fixture = state.fixture()) {
                Phases phases = install(fixture, "sibling", RULE_USING_SIBLING_GLOBAL);
                assertThat(phases.phaseTwo()).as("precondition: it was promoted broken").isTrue();

                // compensate: drop the resource and promote again
                fixture.delete("sibling");
                SessionFixture.capturingConsole(() -> {
                    assertThat(fixture.incrementalBuild("sibling").getAddedMessages()).isEmpty();
                    Results results = fixture.promote();
                    assertThat(results == null || results.getMessages(Message.Level.ERROR).isEmpty())
                            .as("the rollback itself must be clean")
                            .isTrue();
                });

                assertThat(fixture.hasRule("sibling")).as("the broken rule is gone").isFalse();
                assertThat(fixture.session().getFactCount()).as("facts intact").isEqualTo(1);
                assertThat(fixture.hasRule("adult")).as("earlier definitions intact").isTrue();

                // and the session is still usable afterwards
                Phases good = install(fixture, "later", PREAMBLE + """
                        rule "later"
                        when $p : Person(age >= 18)
                        then fired.add("later:" + $p.getName());
                        end
                        """);
                assertThat(good.phaseOne()).isFalse();
                assertThat(good.phaseTwo()).isFalse();
                fixture.session().fireAllRules();
                assertThat(state.fired()).contains("later:Ann");
            }
        }
    }

    @Nested
    @DisplayName("what the engine reports outside its own API")
    class ConsoleOutput {

        @Test
        @DisplayName("C-5: compilation errors are printed by the engine itself")
        void engineWritesCompilationErrorsToTheConsole() {
            Ready state = ready();
            try (SessionFixture fixture = state.fixture()) {
                fixture.write("sibling", """
                        package shell;
                        rule "sibling"
                        when $p : Person()
                        then fired.add(1);
                        end
                        """);
                String console = SessionFixture.capturingConsole(() -> {
                    fixture.incrementalBuild("sibling");
                    fixture.promote();
                });

                assertThat(console)
                        .as("RuleBase must capture this, or it interleaves with the prompt and "
                                + "contradicts what the shell just reported")
                        .contains("Rule Compilation error")
                        .contains("fired cannot be resolved");
            }
        }

        @Test
        @DisplayName("the engine also warns, only in the log, that a changed type orphans facts")
        void engineWarnsAboutTypeInvalidation() {
            Ready state = ready();
            try (SessionFixture fixture = state.fixture()) {
                fixture.write("declare-person", DECLARE_PERSON.replace(
                        "    age  : int\n", "    age  : int\n    email : String\n"));
                String console = SessionFixture.capturingConsole(() -> {
                    fixture.incrementalBuild("declare-person");
                    fixture.promote();
                });

                assertThat(console)
                        .as("the engine knows the facts are orphaned (C-3) and says so as a log "
                                + "line rather than through any API. D-5 does not depend on this "
                                + "message, but it is worth knowing the signal exists")
                        .containsIgnoringCase("shell.Person")
                        .containsIgnoringCase("no longer match");
            }
        }
    }
}
