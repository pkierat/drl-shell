package dev.kierat.drlshell.engine;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.kie.api.KieServices;
import org.kie.api.builder.KieFileSystem;
import org.kie.api.builder.Message;
import org.kie.api.builder.ReleaseId;
import org.kie.api.definition.type.FactType;
import org.kie.api.runtime.KieSession;

/**
 * Pins the import/global split and the once-per-session import binding - the two platform facts
 * imports rest on.
 *
 * <p>Asserts Drools' behavior, not this project's - the regression suite for the next engine
 * upgrade. When one of these fails, the engine has changed and the preamble design needs
 * revisiting; do not adjust the assertion to make it pass.
 *
 * <h2>The instrument matters</h2>
 *
 * The global half is <em>invisible to a cold build</em>. One {@code KieFileSystem} holding the
 * global resource, the declare and the rule, built once with {@code buildAll()}, compiles and fires
 * - see {@link ColdBuildControl}, which asserts exactly that. The constraint says so itself: the
 * initial {@code buildAll()} resolves sibling globals perfectly well. The constraint belongs to
 * <em>adding a rule to a container that already exists</em>, which is what
 * {@link RuleBase} does on every submission and what a REPL does by definition.
 *
 * <p>So the pair that actually distinguishes an import from a global is measured through
 * {@code RuleBase} ({@link ThroughALiveContainer}), and the cold control is kept beside it so a
 * later reader does not mistake "both green" for a refutation and delete the preamble.
 */
class ImportContractTest {

    private static final AtomicInteger SEQUENCE = new AtomicInteger();

    private static final String DECLARE_PING = "package shell;\ndeclare Ping n : int end\n";
    private static final String GLOBAL_ONLY = "package shell;\nglobal java.util.List auditLog;\n";
    private static final String IMPORT_ONLY = "package shell;\nimport java.util.ArrayList;\n";
    private static final String RULE_USING_GLOBAL =
            "package shell;\nrule \"g\" when Ping() then auditLog.add(\"fired\"); end\n";
    private static final String RULE_USING_IMPORT =
            "package shell;\nrule \"i\" when Ping() then new ArrayList<>().size(); end\n";

    @Nested
    @DisplayName("through a live container - the instrument that can see it")
    class ThroughALiveContainer {

        @Test
        @DisplayName("a rule using a global declared in a sibling resource is REJECTED, and "
                + "nothing fires")
        void aSiblingGlobalIsRejected() throws Exception {
            try (RuleBase ruleBase = new RuleBase()) {
                assertThat(ruleBase.add(path(1), GLOBAL_ONLY)).isInstanceOf(RuleBase.BuildResult.Success.class);
                assertThat(ruleBase.add(path(2), DECLARE_PING)).isInstanceOf(RuleBase.BuildResult.Success.class);
                List<String> audit = new ArrayList<>();
                ruleBase.session().setGlobal("auditLog", audit);

                RuleBase.BuildResult result = ruleBase.add(path(3), RULE_USING_GLOBAL);

                assertThat(result).isInstanceOfSatisfying(RuleBase.BuildResult.Rejected.class,
                        rejected -> assertThat(rejected.failures())
                                .extracting(RuleBase.BuildFailure::message)
                                .anySatisfy(message -> assertThat(message).contains("auditLog")));
                assertThat(ruleBase.hasRule("g")).isFalse();

                ruleBase.session().insert(ruleBase.factType("Ping").orElseThrow().newInstance());
                assertThat(ruleBase.session().fireAllRules()).isZero();
                assertThat(audit).isEmpty();
            }
        }

        @Test
        @DisplayName("the same rule using an import declared in a sibling resource SUCCEEDS "
                + "and fires - the whole of the correction")
        void aSiblingImportSucceedsAndFires() throws Exception {
            try (RuleBase ruleBase = new RuleBase()) {
                assertThat(ruleBase.add(path(1), IMPORT_ONLY)).isInstanceOf(RuleBase.BuildResult.Success.class);
                assertThat(ruleBase.add(path(2), DECLARE_PING)).isInstanceOf(RuleBase.BuildResult.Success.class);

                RuleBase.BuildResult result = ruleBase.add(path(3), RULE_USING_IMPORT);

                assertThat(result).isInstanceOf(RuleBase.BuildResult.Success.class);
                assertThat(ruleBase.hasRule("i")).isTrue();
                ruleBase.session().insert(ruleBase.factType("Ping").orElseThrow().newInstance());
                assertThat(ruleBase.session().fireAllRules()).isEqualTo(1);
            }
        }

        @Test
        @DisplayName("an import resource on its own builds, with or without the trailing ';' - at the engine level")
        void anImportOnlyResourceBuildsEitherWay() {
            try (RuleBase terminated = new RuleBase()) {
                assertThat(terminated.add(path(1), "package shell;\nimport java.util.Date;\n"))
                        .isInstanceOf(RuleBase.BuildResult.Success.class);
            }
            try (RuleBase unterminated = new RuleBase()) {
                assertThat(unterminated.add(path(1), "package shell;\nimport java.util.Date\n"))
                        .isInstanceOf(RuleBase.BuildResult.Success.class);
            }
        }

        @Test
        @DisplayName("an unresolvable import is reported by the engine itself - so the shell "
                + "needs no pre-check, only better wording")
        void anUnresolvableImportIsReported() {
            try (RuleBase ruleBase = new RuleBase()) {
                RuleBase.BuildResult result =
                        ruleBase.add(path(1), "package shell;\nimport com.nope.Missing;\n");

                assertThat(result).isInstanceOfSatisfying(RuleBase.BuildResult.Rejected.class,
                        rejected -> assertThat(rejected.failures())
                                .extracting(RuleBase.BuildFailure::message)
                                .anySatisfy(message -> assertThat(message)
                                        .contains("Error importing").contains("com.nope.Missing")));
            }
        }

        @Test
        @DisplayName("an unresolvable STATIC import reports line -1 - not a position in "
                + "anyone's text, and never to be rendered as one")
        void anUnresolvableStaticImportReportsNoUsablePosition() {
            try (RuleBase ruleBase = new RuleBase()) {
                RuleBase.BuildResult result =
                        ruleBase.add(path(1), "package shell;\nimport static com.nope.Missing.thing;\n");

                assertThat(result).isInstanceOfSatisfying(RuleBase.BuildResult.Rejected.class,
                        rejected -> assertThat(rejected.failures())
                                .anySatisfy(failure -> assertThat(failure.line()).isNegative()));
            }
        }
    }

    @Nested
    @DisplayName("a simple name, once bound by an import, is bound for the life of the session")
    class SimpleNameBinding {

        private static final String IMPORT_UTIL_LIST = "package shell;\nimport java.util.List;\n";
        private static final String IMPORT_AWT_LIST = "package shell;\nimport java.awt.List;\n";
        private static final String RULE_USING_LIST =
                "package shell;\nrule \"r\" when $l : List() then end\n";

        @Test
        @DisplayName("adding a second import of the same simple name installs silently - and "
                + "the RULE that uses the name is what gets rejected, later")
        void theSecondImportInstallsAndALaterRuleIsBlamed() {
            try (RuleBase ruleBase = new RuleBase()) {
                assertThat(ruleBase.add(path(1), IMPORT_UTIL_LIST))
                        .isInstanceOf(RuleBase.BuildResult.Success.class);

                assertThat(ruleBase.add(path(2), IMPORT_AWT_LIST))
                        .as("no warning at the point the mistake is made")
                        .isInstanceOf(RuleBase.BuildResult.Success.class);

                assertThat(ruleBase.add(path(3), RULE_USING_LIST))
                        .isInstanceOfSatisfying(RuleBase.BuildResult.Rejected.class, rejected -> {
                            assertThat(rejected.failures()).extracting(RuleBase.BuildFailure::message)
                                    .anySatisfy(message -> assertThat(message).contains("collides"));
                            assertThat(rejected.failures()).extracting(RuleBase.BuildFailure::path)
                                    .as("blamed on the rule, not on either import")
                                    .contains("shell/snippet-3.drl");
                        });
            }
        }

        @Test
        @DisplayName("replacing the first import's resource does not rebind the name")
        void replacingDoesNotRebind() {
            try (RuleBase ruleBase = new RuleBase()) {
                ruleBase.add(path(1), IMPORT_UTIL_LIST);
                assertThat(ruleBase.replace(path(1), path(2), IMPORT_AWT_LIST))
                        .isInstanceOf(RuleBase.BuildResult.Success.class);

                assertThat(ruleBase.add(path(3), RULE_USING_LIST))
                        .isInstanceOf(RuleBase.BuildResult.Rejected.class);
            }
        }

        @Test
        @DisplayName("removing the first import's resource does not rebind the name either")
        void removingDoesNotRebind() {
            try (RuleBase ruleBase = new RuleBase()) {
                ruleBase.add(path(1), IMPORT_UTIL_LIST);
                assertThat(ruleBase.remove(path(1))).isInstanceOf(RuleBase.BuildResult.Success.class);
                ruleBase.add(path(2), IMPORT_AWT_LIST);

                assertThat(ruleBase.add(path(3), RULE_USING_LIST))
                        .isInstanceOf(RuleBase.BuildResult.Rejected.class);
            }
        }

        @Test
        @DisplayName("nor does carrying the rival import in the rule's own resource - it is not "
                + "a resource-scoped binding")
        void carryingTheImportInTheRulesOwnResourceDoesNotRebind() {
            try (RuleBase ruleBase = new RuleBase()) {
                ruleBase.add(path(1), IMPORT_UTIL_LIST);
                ruleBase.remove(path(1));

                assertThat(ruleBase.add(path(2),
                        "package shell;\nimport java.awt.List;\nrule \"r\" when $l : List() then end\n"))
                        .isInstanceOf(RuleBase.BuildResult.Rejected.class);
            }
        }

        @Test
        @DisplayName("the control that makes it a constraint: removing DOES stop the name "
                + "resolving, so resolution and collision-detection are separate records")
        void removingDoesStopTheNameResolving() {
            try (RuleBase ruleBase = new RuleBase()) {
                ruleBase.add(path(1), IMPORT_UTIL_LIST);
                ruleBase.remove(path(1));

                assertThat(ruleBase.add(path(2), RULE_USING_LIST))
                        .isInstanceOfSatisfying(RuleBase.BuildResult.Rejected.class,
                                rejected -> assertThat(rejected.failures())
                                        .extracting(RuleBase.BuildFailure::message)
                                        .anySatisfy(message -> assertThat(message)
                                                .contains("Unable to resolve ObjectType")));
            }
        }

        @Test
        @DisplayName("the second control: re-importing the SAME type is idempotent, by addition "
                + "or by replacement")
        void reImportingTheSameTypeIsIdempotent() {
            try (RuleBase added = new RuleBase()) {
                added.add(path(1), IMPORT_UTIL_LIST);
                assertThat(added.add(path(2), IMPORT_UTIL_LIST)).isInstanceOf(RuleBase.BuildResult.Success.class);
                assertThat(added.add(path(3), RULE_USING_LIST)).isInstanceOf(RuleBase.BuildResult.Success.class);
            }
            try (RuleBase replaced = new RuleBase()) {
                replaced.add(path(1), IMPORT_UTIL_LIST);
                assertThat(replaced.replace(path(1), path(2), IMPORT_UTIL_LIST))
                        .isInstanceOf(RuleBase.BuildResult.Success.class);
                assertThat(replaced.add(path(3), RULE_USING_LIST)).isInstanceOf(RuleBase.BuildResult.Success.class);
            }
        }

        @Test
        @DisplayName("two static imports of the same member name do NOT collide - the "
                + "constraint is about type bindings")
        void twoStaticImportsOfTheSameMemberNameDoNotCollide() {
            try (RuleBase ruleBase = new RuleBase()) {
                ruleBase.add(path(1), "package shell;\nimport static java.lang.Math.max;\n");

                assertThat(ruleBase.add(path(2), "package shell;\nimport static java.lang.Integer.max;\n"))
                        .isInstanceOf(RuleBase.BuildResult.Success.class);
            }
        }
    }

    @Nested
    @DisplayName("the control: a cold buildAll() cannot see the difference at all")
    class ColdBuildControl {

        @Test
        @DisplayName("built cold and all at once, the sibling global compiles AND fires - which is why this must never be "
                + "tested that way")
        void aColdBuildResolvesTheSiblingGlobal() throws Exception {
            KieServices kieServices = KieServices.get();
            ReleaseId releaseId = kieServices.newReleaseId(
                    "dev.kierat.test", "cold-" + SEQUENCE.incrementAndGet(), "1.0.0");
            KieFileSystem fileSystem = kieServices.newKieFileSystem();
            fileSystem.generateAndWritePomXML(releaseId);
            fileSystem.write(path(1), GLOBAL_ONLY);
            fileSystem.write(path(2), DECLARE_PING);
            fileSystem.write(path(3), RULE_USING_GLOBAL);

            List<Message> errors = SessionFixture.capturingConsoleReturning(
                    () -> kieServices.newKieBuilder(fileSystem).buildAll()
                            .getResults().getMessages(Message.Level.ERROR));
            assertThat(errors)
                    .as("a cold build resolves the sibling global, as recorded")
                    .isEmpty();

            KieSession session = kieServices.newKieContainer(releaseId).newKieSession();
            List<String> audit = new ArrayList<>();
            session.setGlobal("auditLog", audit);
            FactType ping = session.getKieBase().getFactType("shell", "Ping");
            session.insert(ping.newInstance());

            assertThat(session.fireAllRules()).isEqualTo(1);
            assertThat(audit).containsExactly("fired");
            session.dispose();
        }
    }

    private static String path(int id) {
        return "src/main/resources/shell/snippet-" + id + ".drl";
    }
}
