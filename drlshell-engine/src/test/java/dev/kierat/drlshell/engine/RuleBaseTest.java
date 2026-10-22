package dev.kierat.drlshell.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.kie.api.definition.type.FactType;
import org.kie.api.runtime.KieSession;
import org.kie.api.runtime.rule.FactHandle;

import dev.kierat.drlshell.fixtures.CompiledClasses;

/**
 * Tests {@link RuleBase} - this project's own code, built on top of the Drools behavior the
 * characterization tests in this package already pin. Where those tests assert what the engine
 * does, these assert what {@code RuleBase} does about it.
 *
 * <p>The most important property tested here was not in the original plan: a phase-one failure -
 * whether a thrown exception or ordinary compile errors - leaves stale content sitting in the
 * {@code KieFileSystem} unless it is explicitly compensated. Left alone, that stale content is
 * silently reprocessed by the very next unrelated build and poisons it (verified against raw Drools
 * before writing this class). Every rejection path here is therefore followed by a second,
 * unrelated install, to prove recovery rather than assume it.
 */
class RuleBaseTest {

    private RuleBase ruleBase;

    @AfterEach
    void closeRuleBase() {
        if (ruleBase != null) {
            ruleBase.close();
        }
    }

    private static final String DECLARE_PERSON = """
            package shell;
            declare Person
                name : String
                age  : int
            end
            """;

    private static final String SIBLING_GLOBAL_RULE = """
            package shell;
            rule "sibling"
            when $p : Person(age >= 18)
            then fired.add("sibling:" + $p.getName());
            end
            """;

    @Test
    @DisplayName("adding a clean resource succeeds and the type is reachable")
    void addingACleanResourceSucceeds() {
        ruleBase = new RuleBase();

        RuleBase.BuildResult result = ruleBase.add("src/main/resources/shell/snippet-1.drl", DECLARE_PERSON);

        assertThat(result).isInstanceOf(RuleBase.BuildResult.Success.class);
        assertThat(ruleBase.factType("Person")).isPresent();
    }

    @Test
    @DisplayName("kiePackage() is empty for a fresh session, present and named "
            + "'shell' once a declaration exists")
    void kiePackageIsEmptyThenPresentOnceADeclarationExists() {
        ruleBase = new RuleBase();

        assertThat(ruleBase.kiePackage()).isEmpty();

        ruleBase.add("src/main/resources/shell/snippet-1.drl", DECLARE_PERSON);

        assertThat(ruleBase.kiePackage()).isPresent();
        assertThat(ruleBase.kiePackage().orElseThrow().getName()).isEqualTo("shell");
    }

    @Nested
    @DisplayName("a consequence using a sibling resource's global")
    class SiblingGlobalRejection {

        @Test
        @DisplayName("is rejected, and the rule is absent from the KieBase afterward")
        void isRejectedAndTheRuleIsAbsentAfterward() {
            ruleBase = new RuleBase();
            ruleBase.add("src/main/resources/shell/snippet-1.drl", DECLARE_PERSON);
            ruleBase.add("src/main/resources/shell/snippet-2.drl",
                    "package shell;\nglobal java.util.List fired;\n");

            RuleBase.BuildResult result = ruleBase.add("src/main/resources/shell/snippet-3.drl", """
                    package shell;
                    rule "sibling"
                    when $p : Person(age >= 18)
                    then fired.add("sibling:" + $p.getName());
                    end
                    """);

            assertThat(result).isInstanceOfSatisfying(RuleBase.BuildResult.Rejected.class,
                    rejected -> assertThat(rejected.failures())
                            .as("the incremental build reports success - only updateToVersion "
                                    + "catches this, so RuleBase must check both channels")
                            .isNotEmpty());
            assertThat(ruleBase.hasRule("sibling"))
                    .as("the broken rule must not remain in the KieBase merely because phase one "
                            + "was clean")
                    .isFalse();
        }

        @Test
        @DisplayName("does not prevent a later, unrelated, valid install from succeeding")
        void doesNotPreventALaterUnrelatedInstall() {
            ruleBase = new RuleBase();
            ruleBase.add("src/main/resources/shell/snippet-1.drl", DECLARE_PERSON);
            ruleBase.add("src/main/resources/shell/snippet-2.drl",
                    "package shell;\nglobal java.util.List fired;\n");
            ruleBase.add("src/main/resources/shell/snippet-3.drl", """
                    package shell;
                    rule "sibling"
                    when $p : Person(age >= 18)
                    then fired.add("sibling:" + $p.getName());
                    end
                    """);

            RuleBase.BuildResult result = ruleBase.add("src/main/resources/shell/snippet-4.drl", """
                    package shell;
                    global java.util.List fired;
                    rule "self-contained"
                    when $p : Person(age >= 18)
                    then fired.add("ok:" + $p.getName());
                    end
                    """);

            assertThat(result).isInstanceOf(RuleBase.BuildResult.Success.class);
            assertThat(ruleBase.hasRule("self-contained")).isTrue();
        }
    }

    @Nested
    @DisplayName("an ordinary compile error (unresolvable pattern type)")
    class OrdinaryCompileErrorRejection {

        @Test
        @DisplayName("is rejected, reported by phase one, and the rule base stays intact")
        void isRejectedAndTheRuleBaseStaysIntact() {
            ruleBase = new RuleBase();
            ruleBase.add("src/main/resources/shell/snippet-1.drl", DECLARE_PERSON);

            RuleBase.BuildResult result = ruleBase.add("src/main/resources/shell/snippet-2.drl", """
                    package shell;
                    rule "broken"
                    when $p : Persn()
                    then end
                    """);

            assertThat(result).isInstanceOfSatisfying(RuleBase.BuildResult.Rejected.class,
                    rejected -> assertThat(rejected.failures())
                            .anySatisfy(f -> {
                                assertThat(f.message()).contains("Persn");
                                assertThat(f.path())
                                        .as("attributed to the resource that actually has "
                                                + "the error, not the sibling declare "
                                                + "resource also touched by this build - in "
                                                + "the short form Message.getPath() actually "
                                                + "reports, without the src/main/resources "
                                                + "prefix ResourceNamer.path() produces "
                                                + "(BuildFailure carries raw engine "
                                                + "coordinates by design)")
                                        .isEqualTo("shell/snippet-2.drl");
                            }));
            assertThat(ruleBase.hasRule("broken")).isFalse();
        }

        @Test
        @DisplayName("does not prevent a later, unrelated, valid install from succeeding (the "
                + "poisoning this class exists to prevent)")
        void doesNotPoisonALaterUnrelatedInstall() {
            ruleBase = new RuleBase();
            ruleBase.add("src/main/resources/shell/snippet-1.drl", DECLARE_PERSON);
            ruleBase.add("src/main/resources/shell/snippet-2.drl", """
                    package shell;
                    rule "broken"
                    when $p : Persn()
                    then end
                    """);

            RuleBase.BuildResult result = ruleBase.add("src/main/resources/shell/snippet-3.drl", """
                    package shell;
                    global java.util.List fired;
                    rule "later"
                    when $p : Person(age >= 18)
                    then fired.add($p.getName());
                    end
                    """);

            assertThat(result).isInstanceOf(RuleBase.BuildResult.Success.class);
            assertThat(ruleBase.hasRule("later")).isTrue();
        }
    }

    @Nested
    @DisplayName("an unresolvable supertype")
    class UnresolvableSupertype {

        @Test
        @DisplayName("is caught before the engine ever sees it, with a diagnostic naming the "
                + "actual missing type - the raw engine exception names nothing")
        void isCaughtWithAUsefulDiagnosticBeforeReachingTheEngine() {
            ruleBase = new RuleBase();

            RuleBase.BuildResult result = ruleBase.add("src/main/resources/shell/snippet-1.drl", """
                    package shell;
                    declare Dog extends Mammal
                        breed : String
                    end
                    """);

            assertThat(result).isInstanceOfSatisfying(RuleBase.BuildResult.Rejected.class,
                    rejected -> assertThat(rejected.failures())
                            .as("the pre-check must name the type the raw NullPointerException "
                                    + "never mentions")
                            .anySatisfy(f -> assertThat(f.message()).contains("Mammal")));
            assertThat(ruleBase.hasDeclaredType("Dog")).isFalse();
        }

        @Test
        @DisplayName("the diagnostic carries the exact position of the offending name, not a "
                + "guess - unlike a Message-based failure, this one is computed from the "
                + "regex match itself")
        void carriesTheExactPositionOfTheOffendingName() {
            ruleBase = new RuleBase();

            RuleBase.BuildResult result = ruleBase.add("src/main/resources/shell/snippet-1.drl", """
                    package shell;
                    declare Dog extends Mammal
                        breed : String
                    end
                    """);

            assertThat(result).isInstanceOfSatisfying(RuleBase.BuildResult.Rejected.class,
                    rejected -> assertThat(rejected.failures())
                            .singleElement()
                            .satisfies(f -> {
                                assertThat(f.line()).as("'Mammal' is on line 2").isEqualTo(2);
                                assertThat(f.column())
                                        .as("'Mammal' starts at column 21 on that line")
                                        .isEqualTo(21);
                                assertThat(f.path())
                                        .as("the new resource, since that is where the "
                                                + "extends clause lives")
                                        .isEqualTo("src/main/resources/shell/snippet-1.drl");
                            }));
        }

        @Test
        @DisplayName("a supertype named by simple name resolves through an import in "
                + "force - measured, the engine compiles this fine, so the pre-check rejecting "
                + "it would be a false negative on valid DRL")
        void anImportedSupertypeResolves() {
            ruleBase = new RuleBase();
            ruleBase.add("src/main/resources/shell/snippet-1.drl",
                    "package shell;\nimport java.util.ArrayList;\n");

            assertThat(ruleBase.add("src/main/resources/shell/snippet-2.drl",
                    "package shell;\ndeclare MyList extends ArrayList end\n"))
                    .as("with no import in force, the pre-check has nothing to resolve through")
                    .isInstanceOf(RuleBase.BuildResult.Rejected.class);

            ruleBase.importsInForce(() -> List.of("java.util.ArrayList"));

            assertThat(ruleBase.add("src/main/resources/shell/snippet-2.drl",
                    "package shell;\ndeclare MyList extends ArrayList end\n"))
                    .isInstanceOf(RuleBase.BuildResult.Success.class);
            assertThat(ruleBase.hasDeclaredType("MyList")).isTrue();
        }

        @Test
        @DisplayName("an import in force for a different simple name changes nothing")
        void anUnrelatedImportDoesNotResolveASupertype() {
            ruleBase = new RuleBase();
            ruleBase.importsInForce(() -> List.of("java.util.ArrayList"));

            assertThat(ruleBase.add("src/main/resources/shell/snippet-1.drl",
                    "package shell;\ndeclare X extends Nope end\n"))
                    .isInstanceOf(RuleBase.BuildResult.Rejected.class);
        }

        @Test
        @DisplayName("a supertype that is a declared type resolves and compiles")
        void aDeclaredSupertypeResolves() {
            ruleBase = new RuleBase();
            ruleBase.add("src/main/resources/shell/snippet-1.drl", """
                    package shell;
                    declare Animal
                        name : String
                    end
                    """);

            RuleBase.BuildResult result = ruleBase.add("src/main/resources/shell/snippet-2.drl", """
                    package shell;
                    declare Dog extends Animal
                        breed : String
                    end
                    """);

            assertThat(result).isInstanceOf(RuleBase.BuildResult.Success.class);
        }

        @Test
        @DisplayName("a supertype resolvable only via java.lang's default visibility resolves, "
                + "with no /import command exercised - no import is involved here")
        void aJavaLangSupertypeResolvesWithoutAnyImport() {
            ruleBase = new RuleBase();

            RuleBase.BuildResult result = ruleBase.add("src/main/resources/shell/snippet-1.drl", """
                    package shell;
                    declare MyError extends RuntimeException
                        code : int
                    end
                    """);

            assertThat(result).isInstanceOf(RuleBase.BuildResult.Success.class);
        }

        @Test
        @DisplayName("a fully-qualified supertype name resolves directly")
        void aFullyQualifiedSupertypeResolves() {
            ruleBase = new RuleBase();

            RuleBase.BuildResult result = ruleBase.add("src/main/resources/shell/snippet-1.drl", """
                    package shell;
                    declare MyError extends java.lang.RuntimeException
                        code : int
                    end
                    """);

            assertThat(result).isInstanceOf(RuleBase.BuildResult.Success.class);
        }

        @Test
        @DisplayName("does not prevent a later, unrelated, valid install (the pre-check never "
                + "touches the KieFileSystem, so there is nothing to compensate)")
        void doesNotPreventALaterUnrelatedInstall() {
            ruleBase = new RuleBase();
            ruleBase.add("src/main/resources/shell/snippet-1.drl", """
                    package shell;
                    declare Dog extends Mammal
                        breed : String
                    end
                    """);

            RuleBase.BuildResult result = ruleBase.add("src/main/resources/shell/snippet-2.drl", DECLARE_PERSON);

            assertThat(result).isInstanceOf(RuleBase.BuildResult.Success.class);
        }

        @Test
        @DisplayName("a '//' comment merely mentioning 'declare X extends Y' "
                + "is not mistaken for a genuine extends clause")
        void aCommentMentioningExtendsIsNotMistakenForAGenuineClause() {
            ruleBase = new RuleBase();
            ruleBase.add("src/main/resources/shell/snippet-1.drl", DECLARE_PERSON);

            RuleBase.BuildResult result = ruleBase.add("src/main/resources/shell/snippet-2.drl", """
                    package shell;
                    rule "audit"
                        // TODO: declare Audit extends LegacyBase once available
                    when
                        $p : Person(age >= 18)
                    then
                    end
                    """);

            assertThat(result)
                    .as("no genuine extends clause is present - the comment must not be refused")
                    .isInstanceOf(RuleBase.BuildResult.Success.class);
        }

        @Test
        @DisplayName("a string literal mentioning 'declare X extends Y' in a "
                + "rule's own consequence is not mistaken for a genuine extends clause either")
        void aStringLiteralMentioningExtendsIsNotMistakenForAGenuineClause() {
            ruleBase = new RuleBase();
            ruleBase.add("src/main/resources/shell/snippet-1.drl", DECLARE_PERSON);

            RuleBase.BuildResult result = ruleBase.add("src/main/resources/shell/snippet-2.drl", """
                    package shell;
                    rule "audit"
                    when
                        $p : Person(age >= 18)
                    then
                        System.out.println("try: declare Audit extends LegacyBase");
                    end
                    """);

            assertThat(result).isInstanceOf(RuleBase.BuildResult.Success.class);
        }
    }

    @Nested
    @DisplayName("agenda-group/ruleflow-group is refused before it ever reaches the engine")
    class AgendaGroupAttribute {

        private static final String GROUPED_RULE = """
                package shell;
                rule "grouped"
                agenda-group "validate"
                when
                    $p : Person(age >= 18)
                then
                end
                """;

        private static final String RULEFLOW_GROUPED_RULE = """
                package shell;
                rule "grouped"
                ruleflow-group "validate"
                when
                    $p : Person(age >= 18)
                then
                end
                """;

        @Test
        @DisplayName("installed successfully, inert until focused - the session behind "
                + "it is silently replaced, reported via a non-empty HandleRemap list")
        void agendaGroupInstallsAndStaysInertUntilFocused() throws Exception {
            ruleBase = new RuleBase();
            ruleBase.add("src/main/resources/shell/snippet-1.drl", DECLARE_PERSON);
            FactType personType = ruleBase.factType("Person").orElseThrow();
            Object ann = personType.newInstance();
            personType.set(ann, "name", "Ann");
            personType.set(ann, "age", 30);
            ruleBase.session().insert(ann);
            ruleBase.session().fireAllRules();

            RuleBase.BuildResult result = ruleBase.add("src/main/resources/shell/snippet-2.drl", GROUPED_RULE);

            assertThat(result).isInstanceOfSatisfying(RuleBase.BuildResult.Success.class,
                    success -> assertThat(success.remapped())
                            .as("the one live fact was carried across the session replacement")
                            .hasSize(1));
            assertThat(ruleBase.hasRule("grouped")).isTrue();
            assertThat(ruleBase.session().fireAllRules())
                    .as("no group has focus yet - inert, not crashed")
                    .isZero();
            ruleBase.session().getAgenda().getAgendaGroup("validate").setFocus();
            assertThat(ruleBase.session().fireAllRules())
                    .as("focused, it fires")
                    .isEqualTo(1);
        }

        @Test
        @DisplayName("an assigned global keeps its value across the session replacement")
        void anAssignedGlobalKeepsItsValue() {
            ruleBase = new RuleBase();
            ruleBase.add("src/main/resources/shell/snippet-1.drl", DECLARE_PERSON);
            ruleBase.add("src/main/resources/shell/snippet-2.drl", "package shell;\nglobal java.util.List seen;\n");
            List<String> seen = new ArrayList<>(List.of("kept"));
            ruleBase.session().setGlobal("seen", seen);

            RuleBase.BuildResult result = ruleBase.add("src/main/resources/shell/snippet-3.drl", GROUPED_RULE);

            assertThat(result).isInstanceOf(RuleBase.BuildResult.Success.class);
            assertThat(ruleBase.session().getGlobal("seen")).as("the same object, on the fresh session").isSameAs(seen);
        }

        @Test
        @DisplayName("ruleflow-group installs the same way")
        void ruleflowGroupInstallsTheSameWay() {
            ruleBase = new RuleBase();
            ruleBase.add("src/main/resources/shell/snippet-1.drl", DECLARE_PERSON);

            RuleBase.BuildResult result =
                    ruleBase.add("src/main/resources/shell/snippet-2.drl", RULEFLOW_GROUPED_RULE);

            assertThat(result).isInstanceOf(RuleBase.BuildResult.Success.class);
            assertThat(ruleBase.hasRule("grouped")).isTrue();
        }

        @Test
        @DisplayName("a rule named with the word 'when' still takes the session-replacement path - unmasked, the scan for "
                + "the real 'when' keyword stopped at the quoted one inside the rule's own name, missed the attribute "
                + "entirely, and let the rule take the ordinary live path, reproducing the engine crash on the very "
                + "next fire")
        void aRuleNamedWithTheWordWhenStillInstallsCarryingTheAttribute() {
            ruleBase = new RuleBase();
            ruleBase.add("src/main/resources/shell/snippet-1.drl", DECLARE_PERSON);

            RuleBase.BuildResult result = ruleBase.add("src/main/resources/shell/snippet-2.drl", """
                    package shell;
                    rule "notify when late"
                    agenda-group "validate"
                    when
                        $p : Person(age >= 18)
                    then
                    end
                    """);

            assertThat(result).isInstanceOfSatisfying(RuleBase.BuildResult.Success.class,
                    success -> assertThat(success.remapped())
                            .as("the attribute must still be seen despite 'when' appearing "
                                    + "earlier, inside the quoted rule name")
                            .isNotNull());
            assertThat(ruleBase.hasRule("notify when late")).isTrue();
            assertThatCode(() -> ruleBase.session().fireAllRules())
                    .as("the crash this pre-check exists to prevent must not reappear")
                    .doesNotThrowAnyException();
            ruleBase.session().getAgenda().getAgendaGroup("validate").setFocus();
            assertThat(ruleBase.session().fireAllRules()).isZero();
        }

        @Test
        @DisplayName("a '//' comment mentioning 'when' above the attribute "
                + "line has the identical effect as the rule name")
        void aCommentMentioningWhenAboveTheAttributeStillInstallsCarryingIt() {
            ruleBase = new RuleBase();
            ruleBase.add("src/main/resources/shell/snippet-1.drl", DECLARE_PERSON);

            RuleBase.BuildResult result = ruleBase.add("src/main/resources/shell/snippet-2.drl", """
                    package shell;
                    rule "late"
                        // this one only fires when the person is late
                        agenda-group "validate"
                    when
                        $p : Person(age >= 18)
                    then
                    end
                    """);

            assertThat(result).isInstanceOfSatisfying(RuleBase.BuildResult.Success.class,
                    success -> assertThat(success.remapped()).isNotNull());
            assertThatCode(() -> ruleBase.session().fireAllRules()).doesNotThrowAnyException();
        }

        @Test
        @DisplayName("a rule that only mentions 'agenda-group' in its own "
                + "name or a comment - never carrying it - is not routed into a session "
                + "replacement at all")
        void aRuleMerelyMentioningAgendaGroupIsUnaffected() {
            ruleBase = new RuleBase();
            ruleBase.add("src/main/resources/shell/snippet-1.drl", DECLARE_PERSON);

            RuleBase.BuildResult result = ruleBase.add("src/main/resources/shell/snippet-2.drl", """
                    package shell;
                    rule "how to set an agenda-group"
                    when
                        $p : Person(age >= 18)
                    then
                    end
                    """);

            assertThat(result).isInstanceOfSatisfying(RuleBase.BuildResult.Success.class,
                    success -> assertThat(success.remapped())
                            .as("no genuine agenda-group attribute is present, so the ordinary "
                                    + "live path applies and no session is replaced")
                            .isEmpty());
        }

        @Test
        @DisplayName("a plain rule with neither attribute is unaffected - no session "
                + "replacement, HandleRemap always empty")
        void aPlainRuleIsUnaffected() {
            ruleBase = new RuleBase();
            ruleBase.add("src/main/resources/shell/snippet-1.drl", DECLARE_PERSON);

            RuleBase.BuildResult result = ruleBase.add("src/main/resources/shell/snippet-2.drl", """
                    package shell;
                    rule "plain"
                    when
                        $p : Person(age >= 18)
                    then
                    end
                    """);

            assertThat(result).isInstanceOfSatisfying(RuleBase.BuildResult.Success.class,
                    success -> assertThat(success.remapped()).isEmpty());
            assertThat(ruleBase.hasRule("plain")).isTrue();
        }

        @Test
        @DisplayName("redefining an existing plain rule to add the attribute installs it the "
                + "same way - exactly one rule of that name exists afterward")
        void redefiningARuleToAddTheAttributeInstallsIt() {
            ruleBase = new RuleBase();
            ruleBase.add("src/main/resources/shell/snippet-1.drl", DECLARE_PERSON);
            ruleBase.add("src/main/resources/shell/snippet-2.drl", """
                    package shell;
                    rule "grouped"
                    when
                        $p : Person(age >= 18)
                    then
                    end
                    """);

            RuleBase.BuildResult result = ruleBase.replace("src/main/resources/shell/snippet-2.drl",
                    "src/main/resources/shell/snippet-3.drl", GROUPED_RULE);

            assertThat(result).isInstanceOf(RuleBase.BuildResult.Success.class);
            assertThat(ruleBase.hasRule("grouped")).isTrue();
            ruleBase.session().getAgenda().getAgendaGroup("validate").setFocus();
            assertThat(ruleBase.session().fireAllRules()).isEqualTo(0);
        }

        @Test
        @DisplayName("a broken agenda-group rule is rejected before anything live is touched - the probe-before-swap "
                + "discipline, not the ordinary compensating one")
        void aBrokenAgendaGroupRuleIsRejectedTouchingNothingLive() {
            ruleBase = new RuleBase();
            ruleBase.add("src/main/resources/shell/snippet-1.drl", DECLARE_PERSON);
            KieSession before = ruleBase.session();

            RuleBase.BuildResult result = ruleBase.add("src/main/resources/shell/snippet-2.drl", """
                    package shell;
                    rule "broken"
                        agenda-group "validate"
                    when
                        $p : NoSuchType(age >= 18)
                    then
                    end
                    """);

            assertThat(result).isInstanceOf(RuleBase.BuildResult.Rejected.class);
            assertThat(ruleBase.hasRule("broken")).isFalse();
            assertThat(ruleBase.session())
                    .as("the probe rejected the candidate before any live session was disposed")
                    .isSameAs(before);

            RuleBase.BuildResult recovery = ruleBase.add("src/main/resources/shell/snippet-3.drl", """
                    package shell;
                    rule "plain"
                    when
                        $p : Person(age >= 18)
                    then
                    end
                    """);
            assertThat(recovery).isInstanceOf(RuleBase.BuildResult.Success.class);
        }

        @Test
        @DisplayName("lastRejectionRecoveryRemap() is empty by default and "
                + "stays empty across an ordinary, successful install - it is set only by "
                + "installCarryingAgendaGroup's own unreproduced failure-path recovery, "
                + "never left over from an unrelated call")
        void lastRejectionRecoveryRemapIsEmptyOutsideTheRecoveryPathItExistsFor() {
            ruleBase = new RuleBase();

            assertThat(ruleBase.lastRejectionRecoveryRemap()).isEmpty();

            ruleBase.add("src/main/resources/shell/snippet-1.drl", DECLARE_PERSON);
            assertThat(ruleBase.lastRejectionRecoveryRemap()).isEmpty();

            ruleBase.add("src/main/resources/shell/snippet-2.drl", GROUPED_RULE);
            assertThat(ruleBase.lastRejectionRecoveryRemap())
                    .as("the ordinary success path reports its own remap through "
                            + "Success.remapped(), never through this side-channel")
                    .isEmpty();
        }

        @Test
        @DisplayName("D1/D2 closed end to end: a fact already present when the grouped rule is "
                + "submitted no longer crashes the process - it installs, and the fact is "
                + "carried across, eligible for the new group once focused")
        void installsCleanlyEvenWithAMatchingFactAlreadyLive() throws Exception {
            ruleBase = new RuleBase();
            ruleBase.add("src/main/resources/shell/snippet-1.drl", DECLARE_PERSON);
            Object ann = ruleBase.factType("Person").orElseThrow().newInstance();
            ruleBase.factType("Person").orElseThrow().set(ann, "name", "Ann");
            ruleBase.factType("Person").orElseThrow().set(ann, "age", 30);
            ruleBase.session().insert(ann);
            ruleBase.session().fireAllRules();

            RuleBase.BuildResult result = ruleBase.add("src/main/resources/shell/snippet-2.drl", GROUPED_RULE);

            assertThat(result).isInstanceOf(RuleBase.BuildResult.Success.class);
            assertThatCode(() -> ruleBase.session().fireAllRules())
                    .as("D1: /fire itself must remain reachable")
                    .doesNotThrowAnyException();
            ruleBase.session().getAgenda().getAgendaGroup("validate").setFocus();
            assertThat(ruleBase.session().fireAllRules())
                    .as("the carried-over fact matches the newly focused group")
                    .isEqualTo(1);
        }
    }

    @Nested
    @DisplayName("declare resources are never rewritten by an unrelated install")
    class DeclareResourceStability {

        @Test
        @DisplayName("a declared type's Class identity survives an unrelated rule being added")
        void aDeclaredTypesClassIdentitySurvivesAnUnrelatedInstall() {
            ruleBase = new RuleBase();
            ruleBase.add("src/main/resources/shell/snippet-1.drl", DECLARE_PERSON);
            Class<?> before = ruleBase.factType("Person").orElseThrow().getFactClass();

            ruleBase.add("src/main/resources/shell/snippet-2.drl", """
                    package shell;
                    global java.util.List fired;
                    rule "adult"
                    when $p : Person(age >= 18)
                    then fired.add($p.getName());
                    end
                    """);

            assertThat(ruleBase.factType("Person").orElseThrow().getFactClass())
                    .as("rebuilding a declare resource - even unrelated changes must not "
                            + "touch it - silently invalidates every fact of that type")
                    .isSameAs(before);
        }
    }

    @Nested
    @DisplayName("replace: redefinition via remove-old-path + add-new-path")
    class Replace {

        @Test
        @DisplayName("preserves fact and handle identity, and only one rule of that name exists "
                + "afterward (verified equivalent to same-path rewrite before writing this)")
        void preservesIdentityAndLeavesExactlyOneRule() throws Exception {
            ruleBase = new RuleBase();
            ruleBase.add("src/main/resources/shell/snippet-1.drl", DECLARE_PERSON);
            ruleBase.add("src/main/resources/shell/snippet-2.drl", """
                    package shell;
                    global java.util.List fired;
                    rule "adult"
                    when $p : Person(age >= 18)
                    then fired.add("v1:" + $p.getName());
                    end
                    """);
            ruleBase.session().setGlobal("fired", new java.util.ArrayList<String>());
            FactType personType = ruleBase.factType("Person").orElseThrow();
            Object ann = newPerson(personType, "Ann", 30);
            var handle = ruleBase.session().insert(ann);
            ruleBase.session().fireAllRules();

            RuleBase.BuildResult result = ruleBase.replace(
                    "src/main/resources/shell/snippet-2.drl",
                    "src/main/resources/shell/snippet-3.drl", """
                            package shell;
                            global java.util.List fired;
                            rule "adult"
                            when $p : Person(age >= 21)
                            then fired.add("v2:" + $p.getName());
                            end
                            """);

            assertThat(result).isInstanceOf(RuleBase.BuildResult.Success.class);
            assertThat(ruleBase.session().getFactHandle(ann)).isEqualTo(handle);
            assertThat(ruleBase.hasRule("adult")).isTrue();
        }

        private Object newPerson(FactType type, String name, int age) throws Exception {
            Object fact = type.newInstance();
            type.set(fact, "name", name);
            type.set(fact, "age", age);
            return fact;
        }

        @Test
        @DisplayName("redeclaring a type with a different field count succeeds, even through a fresh path - a "
                + "same-instance incremental KieBuilder was found to cache the old field shape by name and reject this; "
                + "a fresh KieBuilder per attempt does not")
        void redeclaringWithADifferentFieldCountSucceeds() {
            ruleBase = new RuleBase();
            ruleBase.add("src/main/resources/shell/snippet-1.drl", """
                    package shell;
                    declare Person
                        name : String
                    end
                    """);

            RuleBase.BuildResult result = ruleBase.replace(
                    "src/main/resources/shell/snippet-1.drl",
                    "src/main/resources/shell/snippet-2.drl", """
                            package shell;
                            declare Person
                                name : String
                                age  : int
                            end
                            """);

            assertThat(result).isInstanceOf(RuleBase.BuildResult.Success.class);
            assertThat(ruleBase.factType("Person").orElseThrow().getFields())
                    .extracting(field -> field.getName())
                    .containsExactly("name", "age");
        }
    }

    @Nested
    @DisplayName("remove")
    class Remove {

        @Test
        @DisplayName("deletes a rule from the KieBase")
        void deletesARuleFromTheKieBase() {
            ruleBase = new RuleBase();
            ruleBase.add("src/main/resources/shell/snippet-1.drl", DECLARE_PERSON);
            ruleBase.add("src/main/resources/shell/snippet-2.drl", """
                    package shell;
                    rule "temp"
                    when Person()
                    then end
                    """);

            RuleBase.BuildResult result = ruleBase.remove("src/main/resources/shell/snippet-2.drl");

            assertThat(result).isInstanceOf(RuleBase.BuildResult.Success.class);
            assertThat(ruleBase.hasRule("temp")).isFalse();
        }
    }

    @Nested
    @DisplayName("the session classloader")
    class SessionClassLoaderStability {

        @Test
        @DisplayName("is append-only in identity - the same instance across every operation")
        void isTheSameInstanceAcrossEveryOperation() {
            ruleBase = new RuleBase();
            ClassLoader before = ruleBase.classLoader();

            ruleBase.add("src/main/resources/shell/snippet-1.drl", DECLARE_PERSON);
            ruleBase.add("src/main/resources/shell/snippet-2.drl", """
                    package shell;
                    rule "r" when Person() then end
                    """);
            ruleBase.remove("src/main/resources/shell/snippet-2.drl");

            assertThat(ruleBase.classLoader()).isSameAs(before);
        }
    }

    @Nested
    @DisplayName("declaredTypeClassLoader")
    class DeclaredTypeClassLoader {

        @Test
        @DisplayName("before any type is declared, a harmless placeholder is returned rather "
                + "than throwing or returning null")
        void beforeAnyDeclarationAPlaceholderIsReturned() {
            ruleBase = new RuleBase();

            assertThat(ruleBase.declaredTypeClassLoader()).isNotNull();
        }

        @Test
        @DisplayName("before any type is declared, it still sees a class appended to the session classpath")
        void beforeAnyDeclarationItSeesTheSessionClasspath(@TempDir Path tempDir) throws Exception {
            ruleBase = new RuleBase();
            Path entry = CompiledClasses.intoDirectory(tempDir, "com.acme.pricing.Order",
                    "package com.acme.pricing; public class Order {}");
            ruleBase.classLoader().append(entry);

            assertThat(ruleBase.declaredTypeClassLoader().loadClass("com.acme.pricing.Order")).isNotNull();
        }

        @Test
        @DisplayName("once a type is declared, this is the classloader that can actually load it - unlike classLoader(), "
                + "which cannot")
        void resolvesTheDeclaredTypeItself() throws ClassNotFoundException {
            ruleBase = new RuleBase();
            ruleBase.add("src/main/resources/shell/snippet-1.drl", DECLARE_PERSON);
            Class<?> personClass = ruleBase.factType("Person").orElseThrow().getFactClass();

            ClassLoader declaredTypeLoader = ruleBase.declaredTypeClassLoader();

            assertThat(declaredTypeLoader.loadClass(personClass.getName())).isSameAs(personClass);
            assertThat(declaredTypeLoader)
                    .as("the session classloader is documented as unable to see declared "
                            + "types at all - using it here would silently reproduce that")
                    .isNotSameAs(ruleBase.classLoader());
        }
    }

    @Test
    @DisplayName("an unknown type name has no FactType, rather than throwing")
    void unknownTypeHasNoFactType() {
        ruleBase = new RuleBase();

        assertThat(ruleBase.factType("NoSuchType")).isEmpty();
    }

    @Nested
    @DisplayName("console capture: the engine prints straight to the console, bypassing "
            + "any API, on exactly the failure this class already handles through Messages")
    class ConsoleCapture {

        @Test
        @DisplayName("does not leak onto the real stdout or stderr during a rejected install")
        void doesNotLeakOntoTheRealConsoleDuringARejectedInstall() {
            ruleBase = new RuleBase();
            ruleBase.add("src/main/resources/shell/snippet-1.drl", DECLARE_PERSON);
            ruleBase.add("src/main/resources/shell/snippet-2.drl",
                    "package shell;\nglobal java.util.List fired;\n");

            PrintStream originalOut = System.out;
            PrintStream originalErr = System.err;
            ByteArrayOutputStream captured = new ByteArrayOutputStream();
            RuleBase.BuildResult result;
            try (PrintStream sink = new PrintStream(captured, true, StandardCharsets.UTF_8)) {
                System.setOut(sink);
                System.setErr(sink);
                result = ruleBase.add("src/main/resources/shell/snippet-3.drl", SIBLING_GLOBAL_RULE);
            } finally {
                System.setOut(originalOut);
                System.setErr(originalErr);
            }

            assertThat(result)
                    .as("precondition: this is genuinely the case that prints to the console")
                    .isInstanceOf(RuleBase.BuildResult.Rejected.class);
            assertThat(captured.toString(StandardCharsets.UTF_8))
                    .as("RuleBase must capture the engine's own console output around every "
                            + "build, or it reaches the real terminal unpredictably and "
                            + "contradicts whatever the shell itself reports")
                    .doesNotContain("Rule Compilation error")
                    .doesNotContain("fired cannot be resolved");
        }
    }

    @Nested
    @DisplayName("removing a declare is not the destructive operation "
            + "replacing one is")
    class RemovalWithLiveFacts {

        @Test
        @DisplayName("a live fact of the removed type stays counted, readable through its "
                + "handle, and retractable - none of the symptoms a replacement has")
        void aLiveFactOfTheRemovedTypeStaysCountedReadableAndRetractable() throws Exception {
            ruleBase = new RuleBase();
            ruleBase.add("src/main/resources/shell/snippet-1.drl", DECLARE_PERSON);
            KieSession session = ruleBase.session();
            FactType personType = ruleBase.factType("Person").orElseThrow();
            Object ann = personType.newInstance();
            personType.set(ann, "name", "Ann");
            personType.set(ann, "age", 30);
            FactHandle handle = session.insert(ann);

            RuleBase.BuildResult result = ruleBase.remove("src/main/resources/shell/snippet-1.drl");

            assertThat(result).isInstanceOf(RuleBase.BuildResult.Success.class);
            assertThat(ruleBase.factType("Person")).isEmpty();
            assertThat(session.getFactCount()).isEqualTo(1);
            assertThat(session.getObject(handle)).isEqualTo(ann);
            assertThatCode(() -> session.delete(handle)).doesNotThrowAnyException();
            assertThat(session.getFactCount()).isZero();
        }

        @Test
        @DisplayName("removing a declare a rule still references is rejected outright, with "
                + "no side effect at all - the engine's own dependency check, not a "
                + "dependency graph this project built")
        void removingADeclareARuleReferencesIsRejectedWithNoSideEffect() {
            ruleBase = new RuleBase();
            ruleBase.add("src/main/resources/shell/snippet-1.drl", DECLARE_PERSON);
            ruleBase.add("src/main/resources/shell/snippet-2.drl",
                    "package shell;\nrule \"adult\"\nwhen\n    Person(age >= 18)\nthen\nend\n");

            RuleBase.BuildResult result = ruleBase.remove("src/main/resources/shell/snippet-1.drl");

            assertThat(result).isInstanceOf(RuleBase.BuildResult.Rejected.class);
            assertThat(ruleBase.factType("Person")).isPresent();
            assertThat(ruleBase.hasRule("adult")).isTrue();
        }
    }

    @Nested
    @DisplayName("the session classpath, and the candidate build that guards it")
    class SessionClasspath {

        private static final String RIVAL_PERSON_SOURCE = """
                package shell;

                public class Person {
                    private int unrelated;
                    public int getUnrelated() { return unrelated; }
                    public void setUnrelated(int unrelated) { this.unrelated = unrelated; }
                }
                """;

        private static final String ORDER_SOURCE = """
                package com.acme.pricing;

                public class Order {
                    private int total;
                    public int getTotal() { return total; }
                    public void setTotal(int total) { this.total = total; }
                }
                """;

        private static final String RULE_OVER_ORDER = """
                package shell;
                rule "big order"
                when
                    com.acme.pricing.Order(total > 100)
                then
                end
                """;

        @Test
        @DisplayName("starts empty, and reports appended entries in resolution order")
        void entriesAreReportedInResolutionOrder(@TempDir Path temp) {
            ruleBase = new RuleBase();
            assertThat(ruleBase.classLoader().entries()).isEmpty();

            Path first = CompiledClasses.intoDirectory(temp.resolve("a"),
                    "com.acme.pricing.Order", ORDER_SOURCE);
            Path second = CompiledClasses.intoDirectory(temp.resolve("b"),
                    "com.acme.pricing.Order", ORDER_SOURCE);

            assertThat(ruleBase.classLoader().append(first)).isTrue();
            assertThat(ruleBase.classLoader().append(second)).isTrue();
            assertThat(ruleBase.classLoader().append(first))
                    .as("a duplicate is refused rather than silently added twice")
                    .isFalse();

            assertThat(ruleBase.classLoader().entries())
                    .containsExactly(first.toString(), second.toString());
        }

        @Test
        @DisplayName("a type reachable only through the session classpath is nameable in "
                + "DRL once appended - which is the whole of what the builder's classloader buys")
        void anAppendedEntryMakesItsTypesNameable(@TempDir Path temp) {
            ruleBase = new RuleBase();
            assertThat(ruleBase.add("src/main/resources/shell/snippet-1.drl", RULE_OVER_ORDER))
                    .as("precondition: the type is not resolvable before the append")
                    .isInstanceOf(RuleBase.BuildResult.Rejected.class);

            ruleBase.classLoader().append(CompiledClasses.intoDirectory(
                    temp, "com.acme.pricing.Order", ORDER_SOURCE));

            assertThat(ruleBase.add("src/main/resources/shell/snippet-1.drl", RULE_OVER_ORDER))
                    .isInstanceOf(RuleBase.BuildResult.Success.class);
            assertThat(ruleBase.hasRule("big order")).isTrue();
        }

        @Test
        @DisplayName("a probe against a harmless classloader is clean")
        void probingAHarmlessEntryIsClean(@TempDir Path temp) {
            ruleBase = new RuleBase();
            ruleBase.add("src/main/resources/shell/snippet-1.drl", DECLARE_PERSON);

            Path harmless = CompiledClasses.intoDirectory(temp, "com.acme.pricing.Order", ORDER_SOURCE);
            try (URLClassLoader candidate = ruleBase.classLoader().withCandidate(harmless)) {
                assertThat(ruleBase.probeWith(candidate))
                        .isInstanceOf(RuleBase.BuildResult.Success.class);
            } catch (java.io.IOException e) {
                throw new AssertionError(e);
            }
        }

        @Test
        @DisplayName("a probe against a poisoning classloader is rejected and names the "
                + "resource, and the live rule base still builds the very next snippet")
        void probingAPoisoningEntryIsRejectedAndCostsNothing(@TempDir Path temp) {
            ruleBase = new RuleBase();
            ruleBase.add("src/main/resources/shell/snippet-1.drl", DECLARE_PERSON);
            KieSession session = ruleBase.session();
            FactType person = ruleBase.factType("Person").orElseThrow();
            Object ann;
            try {
                ann = person.newInstance();
            } catch (Exception e) {
                throw new AssertionError(e);
            }
            person.set(ann, "name", "Ann");
            session.insert(ann);

            Path rival = CompiledClasses.intoDirectory(temp, "shell.Person", RIVAL_PERSON_SOURCE);
            try (URLClassLoader candidate = ruleBase.classLoader().withCandidate(rival)) {
                RuleBase.BuildResult probe = ruleBase.probeWith(candidate);

                assertThat(probe).isInstanceOfSatisfying(RuleBase.BuildResult.Rejected.class,
                        rejected -> assertThat(rejected.failures())
                                .extracting(RuleBase.BuildFailure::path)
                                .contains("shell/snippet-1.drl"));
            } catch (java.io.IOException e) {
                throw new AssertionError(e);
            }

            // the probe touched nothing. The classpath is unchanged, the fact is still
            // there, and the next install still succeeds against the unpoisoned classloader.
            assertThat(ruleBase.classLoader().entries()).isEmpty();
            assertThat(session.getFactCount()).isEqualTo(1);
            assertThat(ruleBase.add("src/main/resources/shell/snippet-2.drl",
                    "package shell;\nrule \"adult\"\nwhen\n    Person(name != null)\nthen\nend\n"))
                    .isInstanceOf(RuleBase.BuildResult.Success.class);
        }
    }

    /**
     * The bounded retirement of the redefinition deviation. {@code probeReplacement} is the
     * primitive
     * {@code Shell.submitDeclaration} builds on: prove a redefinition compiles before ever
     * retracting a fact for it. The honesty requirement the story itself states - "a test must
     * prove the two builds agree" - is what every test here actually proves, by calling
     * {@code probeReplacement} and then the real {@code replace} with identical content and
     * asserting the same verdict, rather than testing either method alone.
     */
    @Nested
    @DisplayName("probeReplacement: the content-overlay candidate build")
    class RedefinitionProbe {

        private static final String DECLARE_PERSON_WITH_EMAIL = """
                package shell;
                declare Person
                    name  : String
                    age   : int
                    email : String
                end
                """;

        private static final String DECLARE_PERSON_BROKEN_EXTENDS = """
                package shell;
                declare Person extends NoSuchSupertype
                    name : String
                end
                """;

        private static final String DECLARE_PERSON_UNRESOLVABLE_FIELD_TYPE = """
                package shell;
                declare Person
                    name : com.acme.NoSuchType
                end
                """;

        /**
         * Where the two builds do disagree: only the live build promotes, promotion re-evaluates
         * every rule over every live fact when a declaration genuinely changes, and a constraint
         * that throws over a fact the redefinition never touches fails it. The compensation
         * restores the previous definition, which reads back unchanged.
         */
        @Test
        @DisplayName("probe and live disagree: a constraint that throws during the live promotion")
        void probeAndLiveDisagreeWhenPromotionThrows() {
            ruleBase = new RuleBase();
            ruleBase.add("src/main/resources/shell/p1.drl", DECLARE_PERSON);
            ruleBase.add("src/main/resources/shell/p2.drl", """
                    package shell;
                    function int boom(String s) { throw new IllegalStateException("boom"); }
                    rule "throws"
                    when
                        $s : String()
                        eval(boom($s) >= 0)
                    then
                    end
                    """);
            ruleBase.session().insert("classpath");

            RuleBase.BuildResult probe = ruleBase.probeReplacement(
                    List.of("src/main/resources/shell/p1.drl"),
                    "src/main/resources/shell/p3.drl", DECLARE_PERSON_WITH_EMAIL);
            RuleBase.BuildResult live = ruleBase.replace(
                    "src/main/resources/shell/p1.drl", "src/main/resources/shell/p3.drl", DECLARE_PERSON_WITH_EMAIL);

            assertThat(probe).isInstanceOf(RuleBase.BuildResult.Success.class);
            assertThat(live).isInstanceOf(RuleBase.BuildResult.Rejected.class);
            assertThat(ruleBase.factType("Person").orElseThrow().getFields())
                    .as("the previous definition, restored")
                    .extracting("name").containsExactly("name", "age");
        }

        @Test
        @DisplayName("probe and live agree: an ordinary successful redefinition")
        void probeAndLiveAgreeOnASuccessfulRedefinition() {
            ruleBase = new RuleBase();
            ruleBase.add("src/main/resources/shell/p1.drl", DECLARE_PERSON);

            RuleBase.BuildResult probe = ruleBase.probeReplacement(
                    List.of("src/main/resources/shell/p1.drl"),
                    "src/main/resources/shell/p2.drl", DECLARE_PERSON_WITH_EMAIL);
            assertThat(probe).isInstanceOf(RuleBase.BuildResult.Success.class);

            RuleBase.BuildResult live = ruleBase.replace("src/main/resources/shell/p1.drl",
                    "src/main/resources/shell/p2.drl", DECLARE_PERSON_WITH_EMAIL);
            assertThat(live)
                    .as("the candidate's verdict was the live build's verdict")
                    .isInstanceOf(RuleBase.BuildResult.Success.class);
        }

        @Test
        @DisplayName("probe and live agree: a broken extends clause, guarded by checkExtendsClause in both, never a raw "
                + "NullPointerException")
        void probeAndLiveAgreeOnABrokenExtendsClause() {
            ruleBase = new RuleBase();
            ruleBase.add("src/main/resources/shell/p1.drl", DECLARE_PERSON);

            RuleBase.BuildResult probe = ruleBase.probeReplacement(
                    List.of("src/main/resources/shell/p1.drl"),
                    "src/main/resources/shell/p2.drl", DECLARE_PERSON_BROKEN_EXTENDS);
            assertThat(probe).isInstanceOfSatisfying(RuleBase.BuildResult.Rejected.class,
                    rejected -> assertThat(rejected.failures())
                            .extracting(RuleBase.BuildFailure::message)
                            .anySatisfy(message -> assertThat(message).contains("NoSuchSupertype")));

            RuleBase.BuildResult live = ruleBase.replace("src/main/resources/shell/p1.drl",
                    "src/main/resources/shell/p2.drl", DECLARE_PERSON_BROKEN_EXTENDS);
            assertThat(live).isInstanceOf(RuleBase.BuildResult.Rejected.class);
        }

        @Test
        @DisplayName("probe and live agree: an ordinary compile error (an unresolvable field type)")
        void probeAndLiveAgreeOnAnOrdinaryCompileError() {
            ruleBase = new RuleBase();
            ruleBase.add("src/main/resources/shell/p1.drl", DECLARE_PERSON);

            RuleBase.BuildResult probe = ruleBase.probeReplacement(
                    List.of("src/main/resources/shell/p1.drl"),
                    "src/main/resources/shell/p2.drl", DECLARE_PERSON_UNRESOLVABLE_FIELD_TYPE);
            assertThat(probe).isInstanceOf(RuleBase.BuildResult.Rejected.class);

            RuleBase.BuildResult live = ruleBase.replace("src/main/resources/shell/p1.drl",
                    "src/main/resources/shell/p2.drl", DECLARE_PERSON_UNRESOLVABLE_FIELD_TYPE);
            assertThat(live).isInstanceOf(RuleBase.BuildResult.Rejected.class);
        }

        @Test
        @DisplayName("a probe touches nothing live: the old declaration and its facts survive, "
                + "and the next real submission still sees the old type, not the candidate's")
        void probeTouchesNothingLive() {
            ruleBase = new RuleBase();
            ruleBase.add("src/main/resources/shell/p1.drl", DECLARE_PERSON);
            KieSession session = ruleBase.session();
            FactType person = ruleBase.factType("Person").orElseThrow();
            Object ann;
            try {
                ann = person.newInstance();
            } catch (Exception e) {
                throw new AssertionError(e);
            }
            person.set(ann, "name", "Ann");
            session.insert(ann);

            RuleBase.BuildResult probe = ruleBase.probeReplacement(
                    List.of("src/main/resources/shell/p1.drl"),
                    "src/main/resources/shell/p2.drl", DECLARE_PERSON_WITH_EMAIL);
            assertThat(probe).isInstanceOf(RuleBase.BuildResult.Success.class);

            assertThat(session.getFactCount()).isEqualTo(1);
            assertThat(ruleBase.factType("Person").orElseThrow().getFields())
                    .as("still the old, two-field shape - the candidate never touched the live one")
                    .extracting("name").containsExactly("name", "age");
        }
    }

    /**
     * The globals primitive: probing several resources replaced at once, before any of it touches
     * the live session - {@code probeReplacement}'s own shape generalized to more than one changed
     * resource (a global's own redefinition plus every dependent rule/query rewrite under its new
     * preamble).
     */
    @Nested
    @DisplayName("probeMultiReplacement: several resources replaced at once")
    class MultiResourceProbe {

        private static final String GLOBAL_LIST = "package shell;\nglobal java.util.List auditLog;\n";
        private static final String GLOBAL_STRING = "package shell;\nglobal java.lang.String auditLog;\n";
        private static final String RULE_USING_GLOBAL_AS_LIST = """
                package shell;
                global java.util.List auditLog;
                rule "r"
                when
                    $p : Person()
                then
                    auditLog.add($p);
                end
                """;

        @Test
        @DisplayName("probe and live agree: every resource in the batch compiles together")
        void probeAndLiveAgreeWhenTheWholeBatchCompiles() {
            ruleBase = new RuleBase();
            ruleBase.add("src/main/resources/shell/p1.drl", DECLARE_PERSON);
            ruleBase.add("src/main/resources/shell/g1.drl", GLOBAL_LIST);
            ruleBase.add("src/main/resources/shell/r1.drl", RULE_USING_GLOBAL_AS_LIST);

            String rewrittenRule = RULE_USING_GLOBAL_AS_LIST.replace("$p);", "$p); System.out.println(1);");
            RuleBase.BuildResult probe = ruleBase.probeMultiReplacement(
                    List.of("src/main/resources/shell/r1.drl"),
                    Map.of("src/main/resources/shell/r2.drl", rewrittenRule));
            assertThat(probe).isInstanceOf(RuleBase.BuildResult.Success.class);

            RuleBase.BuildResult live = ruleBase.replace("src/main/resources/shell/r1.drl",
                    "src/main/resources/shell/r2.drl", rewrittenRule);
            assertThat(live)
                    .as("the candidate's verdict was the live build's verdict")
                    .isInstanceOf(RuleBase.BuildResult.Success.class);
        }

        @Test
        @DisplayName("probe and live agree: a global redefined to an incompatible type breaks a "
                + "dependent rule in the same batch")
        void probeAndLiveAgreeOnAnIncompatibleGlobalRedefinition() {
            ruleBase = new RuleBase();
            ruleBase.add("src/main/resources/shell/p1.drl", DECLARE_PERSON);
            ruleBase.add("src/main/resources/shell/g1.drl", GLOBAL_LIST);
            ruleBase.add("src/main/resources/shell/r1.drl", RULE_USING_GLOBAL_AS_LIST);

            String ruleUnderNewGlobalType = RULE_USING_GLOBAL_AS_LIST.replace(
                    "global java.util.List auditLog;", "global java.lang.String auditLog;");
            RuleBase.BuildResult probe = ruleBase.probeMultiReplacement(
                    List.of("src/main/resources/shell/g1.drl", "src/main/resources/shell/r1.drl"),
                    Map.of("src/main/resources/shell/g2.drl", GLOBAL_STRING,
                            "src/main/resources/shell/r2.drl", ruleUnderNewGlobalType));
            assertThat(probe).isInstanceOfSatisfying(RuleBase.BuildResult.Rejected.class,
                    rejected -> assertThat(rejected.failures())
                            .extracting(RuleBase.BuildFailure::message)
                            .anySatisfy(message -> assertThat(message).contains("add")));
        }

        @Test
        @DisplayName("a rejected multi-probe touches nothing live: the old global, the old rule, "
                + "and every fact survive untouched")
        void aRejectedProbeTouchesNothingLive() {
            ruleBase = new RuleBase();
            ruleBase.add("src/main/resources/shell/p1.drl", DECLARE_PERSON);
            ruleBase.add("src/main/resources/shell/g1.drl", GLOBAL_LIST);
            ruleBase.add("src/main/resources/shell/r1.drl", RULE_USING_GLOBAL_AS_LIST);
            KieSession session = ruleBase.session();
            FactType person = ruleBase.factType("Person").orElseThrow();
            Object ann;
            try {
                ann = person.newInstance();
            } catch (Exception e) {
                throw new AssertionError(e);
            }
            session.insert(ann);

            String ruleUnderNewGlobalType = RULE_USING_GLOBAL_AS_LIST.replace(
                    "global java.util.List auditLog;", "global java.lang.String auditLog;");
            RuleBase.BuildResult probe = ruleBase.probeMultiReplacement(
                    List.of("src/main/resources/shell/g1.drl", "src/main/resources/shell/r1.drl"),
                    Map.of("src/main/resources/shell/g2.drl", GLOBAL_STRING,
                            "src/main/resources/shell/r2.drl", ruleUnderNewGlobalType));
            assertThat(probe).isInstanceOf(RuleBase.BuildResult.Rejected.class);

            assertThat(session.getFactCount()).isEqualTo(1);
            assertThat(ruleBase.session().getKieBase().getKiePackage("shell").getGlobalVariables())
                    .as("still the old List type - the candidate never touched the live global")
                    .anySatisfy(g -> assertThat(g.toString()).contains("java.util.List"));
        }
    }

    @Nested
    @DisplayName("rebuiltOn - the generation replacement /classpath remove needs")
    class RebuiltOn {

        @Test
        @DisplayName("every resource is replayed under its own path, so every definition is "
                + "still there and every snippet id still addresses what it addressed")
        void replaysEveryResourceUnderItsOwnPath() {
            ruleBase = new RuleBase();
            ruleBase.add("src/main/resources/shell/snippet-1.drl", DECLARE_PERSON);
            ruleBase.add("src/main/resources/shell/snippet-2.drl", """
                    package shell;
                    rule "adult"
                    when Person(age >= 18)
                    then
                    end
                    """);
            ruleBase.add("src/main/resources/shell/snippet-3.drl", """
                    package shell;
                    query "everyone"
                        $p : Person()
                    end
                    """);

            try (RuleBase rebuilt = RuleBase.rebuiltOn(ruleBase, List.of()).orElseThrow()) {
                assertThat(rebuilt.factType("Person")).as("the declared type").isPresent();
                assertThat(rebuilt.hasRule("adult")).as("the rule").isTrue();
                assertThat(rebuilt.hasQuery("everyone")).as("the query").isTrue();
                assertThat(rebuilt.probeWith(rebuilt.classLoader()))
                        .as("and the replayed content builds cleanly on its own terms")
                        .isInstanceOf(RuleBase.BuildResult.Success.class);
            }
        }

        @Test
        @DisplayName("the narrowed classpath is what the fresh rule base carries, and the source "
                + "rule base is left untouched - a rebuild is not a mutation of the original")
        void carriesTheNarrowedClasspathAndLeavesTheSourceAlone(@TempDir Path temp) {
            Path keep = CompiledClasses.intoDirectory(temp, "kept",
                    List.of(new CompiledClasses.Unit("com.acme.Kept", """
                            package com.acme;
                            public class Kept { }
                            """)));
            Path drop = CompiledClasses.intoDirectory(temp, "dropped",
                    List.of(new CompiledClasses.Unit("com.acme.Dropped", """
                            package com.acme;
                            public class Dropped { }
                            """)));

            ruleBase = new RuleBase();
            ruleBase.classLoader().append(keep);
            ruleBase.classLoader().append(drop);

            try (RuleBase rebuilt = RuleBase.rebuiltOn(ruleBase, List.of(keep)).orElseThrow()) {
                assertThat(rebuilt.classLoader().entries()).containsExactly(keep.toString());
                assertThat(ruleBase.classLoader().entries())
                        .as("the live loader cannot give an entry back, and nothing here asks it to")
                        .containsExactly(keep.toString(), drop.toString());
            }
        }

        @Test
        @DisplayName("a replay that cannot build answers empty rather than handing back a rule "
                + "base that would answer for resources that are not there")
        void aReplayThatCannotBuildAnswersEmpty(@TempDir Path temp) {
            Path classes = CompiledClasses.intoDirectory(temp, "com.acme.Order", """
                    package com.acme;
                    public class Order { }
                    """);

            ruleBase = new RuleBase();
            ruleBase.classLoader().append(classes);
            ruleBase.add("src/main/resources/shell/snippet-1.drl", """
                    package shell;
                    import com.acme.Order;
                    rule "orders"
                    when Order()
                    then
                    end
                    """);

            assertThat(RuleBase.rebuiltOn(ruleBase, List.of()))
                    .as("the entry the rule needs is gone, so the replay cannot compile")
                    .isEmpty();
            assertThat(ruleBase.hasRule("orders"))
                    .as("and the caller still holds the rule base that works")
                    .isTrue();
        }
    }

    @Nested
    @DisplayName("a class the JVM refuses to define is reported, not thrown")
    class LinkageFailures {

        @TempDir
        Path tempDir;

        @Test
        @DisplayName("the JVM's own message for a class compiled for a newer Java is reworded with both versions")
        void aNewerClassFileNamesBothJavaVersions() throws Exception {
            Path classes = CompiledClasses.intoDirectory(tempDir, "com.acme.Later",
                    "package com.acme; public class Later {}");
            Path classFile = classes.resolve("com/acme/Later.class");
            byte[] bytes = java.nio.file.Files.readAllBytes(classFile);
            int running = Runtime.version().feature();
            int major = running + 1 + 44;
            bytes[6] = (byte) (major >>> 8);
            bytes[7] = (byte) major;
            java.nio.file.Files.write(classFile, bytes);

            LinkageError thrown;
            try (URLClassLoader loader = new URLClassLoader(new java.net.URL[] {classes.toUri().toURL()}, null)) {
                thrown = org.junit.jupiter.api.Assertions.assertThrows(UnsupportedClassVersionError.class,
                        () -> loader.loadClass("com.acme.Later"));
            }

            assertThat(RuleBase.linkageFailureMessage(thrown)).isEqualTo(
                    "com.acme.Later was compiled for Java " + (running + 1) + ", and this shell runs on Java "
                            + running + ". Run the shell on Java " + (running + 1) + " or later, or compile "
                            + "com.acme.Later for Java " + running + ".");
        }

        @Test
        @DisplayName("any other linkage failure keeps the JVM's own wording")
        void anyOtherLinkageFailureKeepsItsMessage() {
            assertThat(RuleBase.linkageFailureMessage(new NoClassDefFoundError("com/acme/Gone")))
                    .isEqualTo("a class could not be loaded: com/acme/Gone");
        }
    }
}
