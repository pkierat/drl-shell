package dev.kierat.drlshell;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.kie.api.definition.type.FactType;
import org.kie.api.runtime.rule.FactHandle;

import dev.kierat.drlshell.command.CommandRegistry;
import dev.kierat.drlshell.command.ShellCommand;
import dev.kierat.drlshell.definitions.SnippetKind;
import dev.kierat.drlshell.fixtures.CompiledClasses;
import dev.kierat.drlshell.definitions.SnippetStatus;
import dev.kierat.drlshell.render.TextRenderer;

/**
 * {@code Shell.execute} is the single seam - every assertion here is on the
 * {@code Outcome} it returns or on {@link Shell#factType}, the one other public method, never on
 * internals {@code Shell} does not expose. That is deliberate: it is the same discipline the
 * Cucumber steps in {@code acceptance/DeclareFactTypesSteps} already follow, and the no-corruption
 * guarantee is provable this way without a test-only backdoor into {@code SnippetStore} or {@code
 * RuleBase} - a failed redefinition leaving {@code factType(name)}'s identity untouched is exactly
 * what "the session is unchanged" means from a caller's point of view.
 */
class ShellTest {

    private final Shell shell = new Shell();

    @AfterEach
    void closeShell() {
        shell.close();
    }

    @Test
    @DisplayName("three execute calls - declare, a field line, "
            + "end - return two continuation signals and then a Defined")
    void threeCallsBufferThenDefine() {
        assertThat(shell.execute("declare Person")).as("still buffering").isEmpty();
        assertThat(shell.execute("    name : String")).as("still buffering").isEmpty();

        Optional<Outcome> result = shell.execute("end");

        assertThat(result).isPresent();
        assertThat(result.orElseThrow()).isInstanceOfSatisfying(Outcome.Defined.class,
                defined -> {
                    assertThat(defined.name()).isEqualTo("Person");
                    assertThat(defined.fields())
                            .extracting(Outcome.FieldSpec::name, Outcome.FieldSpec::type)
                            .containsExactly(
                                    org.assertj.core.groups.Tuple.tuple("name", "String"));
                });
    }

    @Test
    @DisplayName("one execute call already holding a complete snippet defines immediately, "
            + "with no buffering step - the shape ShellFixture.submit relies on")
    void aSingleCallWithTheWholeSnippetDefinesImmediately() {
        Optional<Outcome> result = shell.execute("""
                declare Person
                    name : String
                    age  : int
                end
                """);

        assertThat(result).isPresent();
        assertThat(result.orElseThrow()).isInstanceOf(Outcome.Defined.class);
    }

    @Test
    @DisplayName("redefining a type returns TypeRedefined, naming both the new and "
            + "previous snippet ids, and factType still resolves under the fields just declared")
    void redefiningReturnsTypeRedefinedNamingBothIds() {
        Outcome.Defined first = (Outcome.Defined) shell.execute("""
                declare Person
                    name : String
                end
                """).orElseThrow();

        Outcome second = shell.execute("""
                declare Person
                    name : String
                    age  : int
                end
                """).orElseThrow();

        assertThat(second).isInstanceOfSatisfying(Outcome.TypeRedefined.class, redefined -> {
            assertThat(redefined.name()).isEqualTo("Person");
            assertThat(redefined.previousSnippetId()).isEqualTo(first.snippetId());
            assertThat(redefined.snippetId()).isNotEqualTo(first.snippetId());
            assertThat(redefined.fields())
                    .extracting(Outcome.FieldSpec::name)
                    .containsExactly("name", "age");
            assertThat(redefined.retracted())
                    .as("no facts of the type existed yet")
                    .isEmpty();
        });
    }

    @Nested
    @DisplayName("a rejected snippet leaves the session exactly as it was")
    class Pristine {

        @Test
        @DisplayName("an unresolvable supertype is rejected, and the type is never registered")
        void anUnresolvableSupertypeIsRejectedAndNeverRegistered() {
            Optional<Outcome> result = shell.execute("""
                    declare Dog extends Mammal
                        breed : String
                    end
                    """);

            assertThat(result.orElseThrow()).isInstanceOf(Outcome.Rejected.class);
            assertThat(shell.ruleBase().factType("Dog").orElse(null)).isNull();
        }

        @Test
        @DisplayName("a failed redefinition leaves the previous generation of the type in "
                + "place, identity and all - not merely a same-shaped replacement")
        void aFailedRedefinitionLeavesThePreviousGenerationInPlace() {
            shell.execute("""
                    declare Cat
                        name : String
                    end
                    """);
            Class<?> before = shell.ruleBase().factType("Cat").orElse(null).getFactClass();

            Optional<Outcome> result = shell.execute("""
                    declare Cat extends NoSuchSupertype
                        name : String
                    end
                    """);

            assertThat(result.orElseThrow()).isInstanceOf(Outcome.Rejected.class);
            assertThat(shell.ruleBase().factType("Cat").orElse(null).getFactClass())
                    .as("the old generation must still be the one live, not a "
                            + "same-shaped rebuild of it")
                    .isSameAs(before);
        }

        @Test
        @DisplayName("a declare redefinition that breaks a different, "
                + "already-active rule's own compile is located in the RULE's own text and "
                + "line numbers, not quoted against the declare block the author just typed - "
                + "RuleBase's own full buildAll() (class Javadoc) can report a failure against "
                + "any active resource, not only the one just submitted")
        void aDeclareRedefinitionBreakingAnotherRuleIsLocatedInThatRulesOwnText() {
            shell.execute("""
                    declare Person
                        name : String
                        age  : int
                    end
                    """);
            Outcome.Defined rule = (Outcome.Defined) shell.execute("""
                    rule "adult"
                    when
                        $p : Person(age >= 18)
                    then
                    end
                    """).orElseThrow();

            // Person no longer has an "age" field at all - the declare block just submitted
            // compiles cleanly on its own; only the RULE's own constraint ("age >= 18"),
            // unrelated text the author did not just type, breaks.
            Optional<Outcome> result = shell.execute("""
                    declare Person
                        name : String
                    end
                    """);

            assertThat(result.orElseThrow()).isInstanceOfSatisfying(Outcome.Rejected.class,
                    rejected -> assertThat(rejected.diagnostics()).singleElement().satisfies(d -> {
                        assertThat(d.snippetId().value())
                                .as("the failure belongs to the rule's own snippet, not the "
                                        + "declare block just submitted")
                                .isEqualTo(rule.snippetId());
                        assertThat(d.sourceLine())
                                .as("quoted from the rule's own text - the declare block has "
                                        + "no \"age >= 18\" constraint anywhere in it to quote "
                                        + "instead")
                                .contains("age >= 18");
                        assertThat(d.message())
                                .as("names which definition actually has the problem")
                                .contains("adult");
                    }));
        }
    }

    @Nested
    @DisplayName("redefining a fact type retracts its facts")
    class RedefineFactType {

        @Test
        @DisplayName("closes the milestone plan's own reproduced "
                + "defect - redeclaring with facts present no longer leaves silent zombies")
        void redeclaringWithFactsPresentRetractsThemInsteadOfOrphaningThem() {
            declarePerson();
            shell.execute("/insert Person(name = \"Ann\", age = 30)");
            shell.execute("/insert Person(name = \"Bob\", age = 12)");

            Outcome outcome = shell.execute("""
                    declare Person
                        name  : String
                        age   : int
                        email : String
                    end
                    """).orElseThrow();

            assertThat(outcome).isInstanceOfSatisfying(Outcome.TypeRedefined.class,
                    redefined -> assertThat(redefined.retracted())
                            .extracting(Outcome.FactRow::typeName)
                            .containsExactly("Person", "Person"));
            assertThat(shell.ruleBase().session().getFactCount())
                    .as("the defect this story closes: getFactCount() must now agree with /facts")
                    .isZero();
            assertThat(shell.execute("/facts").orElseThrow()).isInstanceOfSatisfying(
                    Outcome.FactsListed.class, listed -> assertThat(listed.rows()).isEmpty());
            assertThat(shell.execute("/fire").orElseThrow()).isInstanceOfSatisfying(
                    Outcome.RulesFired.class, fired -> assertThat(fired.total()).isZero());
        }

        @Test
        @DisplayName("facts of an unrelated type are never touched by a Person redefinition")
        void redeclaringPersonAlsoRetractsAnUnrelatedTypesFacts() {
            // A genuine declare change regenerates every declared type's class, Order's included,
            // so this is not a defect this story could fix by retracting Person alone - the sweep
            // must cover every declared type, or Order's facts would become permanently
            // unretractable zombies the moment Person's redefinition regenerates Order's class too.
            declarePerson();
            shell.execute("declare Order\n    total : double\nend");
            shell.execute("/insert Person(name = \"Ann\", age = 30)");
            shell.execute("/insert Order(total = 9.99)");

            Outcome outcome = shell.execute("""
                    declare Person
                        name  : String
                        age   : int
                        email : String
                    end
                    """).orElseThrow();

            assertThat(outcome).isInstanceOfSatisfying(Outcome.TypeRedefined.class,
                    redefined -> assertThat(redefined.retracted())
                            .extracting(Outcome.FactRow::typeName)
                            .containsExactlyInAnyOrder("Person", "Order"));
            assertThat(shell.ruleBase().session().getFactCount()).isZero();
            assertThat(shell.execute("/facts").orElseThrow()).isInstanceOfSatisfying(
                    Outcome.FactsListed.class, listed -> assertThat(listed.rows()).isEmpty());
        }

        @Test
        @DisplayName("a broken redefinition with no facts present is still a plain Rejected - nothing is lost when there "
                + "is nothing to lose")
        void brokenRedefinitionWithNoFactsPresentIsAnOrdinaryRejected() {
            declarePerson();

            Outcome outcome = shell.execute("""
                    declare Person extends NoSuchSupertype
                        name : String
                    end
                    """).orElseThrow();

            assertThat(outcome).isExactlyInstanceOf(Outcome.Rejected.class);
        }

        @Nested
        @DisplayName("a broken redefinition with facts present costs nothing, as the amended story requires")
        class BrokenRedefinitionWithFactsPresent {

            /**
             * Was {@code reportsFailureAndListsWhatWasRetractedWhilePreviousTypeStaysInForce},
             * asserting the exact opposite: through {@code 0.3.0} a broken redefinition still
             * retracted every declared type's facts, because a stale handle cannot be retracted,
             * forcing the shell to commit to the retraction before knowing whether the redefinition
             * would compile. Watched failing against that code - {@code Outcome.Rejected} was not
             * the type it returned - before {@code RuleBase.probeReplacement} existed to make this
             * true.
             */
            @Test
            @DisplayName("an ordinary Rejected, not TypeRedefinitionFailed: nothing is "
                    + "retracted, the previous type and its facts are untouched")
            void bothTheOutcomeAndTheFactsShowNothingWasTouched() {
                declarePerson();
                shell.execute("""
                        rule "adult"
                        when
                            $p : Person(age >= 18)
                        then
                        end
                        """);
                shell.execute("/insert Person(name = \"Ann\", age = 30)");
                FactType personBeforeAttempt = shell.ruleBase().factType("Person").orElse(null);

                Outcome outcome = shell.execute("""
                        declare Person extends NoSuchSupertype
                            name : String
                            age  : int
                        end
                        """).orElseThrow();

                assertThat(outcome)
                        .as("the ordinary shape, not the deviation's own - nothing was lost, "
                                + "so there is nothing to report losing")
                        .isExactlyInstanceOf(Outcome.Rejected.class);
                assertThat(shell.ruleBase().factType("Person").orElse(null))
                        .as("the exact same generated Class, not merely an equal-looking one")
                        .isSameAs(personBeforeAttempt);
                assertThat(shell.ruleBase().session().getFactCount()).isEqualTo(1);
                assertThat(shell.execute("/facts").orElseThrow()).isInstanceOfSatisfying(
                        Outcome.FactsListed.class, listed -> assertThat(listed.rows())
                                .as("Ann is not merely counted - still readable through her handle")
                                .singleElement().satisfies(row -> assertThat(row.fields())
                                        .extracting(Outcome.FieldValue::value)
                                        .contains("\"Ann\"", "30")));

                Outcome fired = shell.execute("/fire").orElseThrow();
                assertThat(fired).isInstanceOfSatisfying(Outcome.RulesFired.class,
                        rulesFired -> assertThat(rulesFired.total())
                                .as("Ann still matches the rule that was already in force - "
                                        + "not merely still present, still live")
                                .isEqualTo(1));
            }

            @Test
            @DisplayName("the diagnostic is the ordinary compilation error, saying nothing "
                    + "about lost facts, because none were lost")
            void theDiagnosticSaysNothingAboutLostFacts() {
                declarePerson();
                shell.execute("/insert Person(name = \"Ann\", age = 30)");

                Outcome outcome = shell.execute("""
                        declare Person extends NoSuchSupertype
                            name : String
                            age  : int
                        end
                        """).orElseThrow();

                assertThat(outcome).isInstanceOfSatisfying(Outcome.Rejected.class,
                        rejected -> assertThat(rejected.diagnostics()).isNotEmpty());
                String rendered = TextRenderer.render(outcome,
                        new TextRenderer.Options(false, false, TextRenderer.DEFAULT_TABLE_WIDTH))
                        .orElseThrow();
                assertThat(rendered)
                        .contains("Rule base and working memory unchanged")
                        .doesNotContain("Retracted")
                        .doesNotContain("could not be restored");
            }
        }

        private void declarePerson() {
            shell.execute("""
                    declare Person
                        name : String
                        age  : int
                    end
                    """);
        }
    }

    @Nested
    @DisplayName("rules")
    class Rules {

        @Test
        @DisplayName("a rule submitted against an "
                + "already-declared type returns Defined naming it")
        void submittingARuleReturnsDefinedNamingIt() {
            declarePerson();

            Optional<Outcome> result = shell.execute("""
                    rule "adult"
                    when
                        $p : Person(age >= 18)
                    then
                    end
                    """);

            assertThat(result.orElseThrow()).isInstanceOfSatisfying(Outcome.Defined.class,
                    defined -> {
                        assertThat(defined.name()).isEqualTo("adult");
                        assertThat(defined.kind()).isEqualTo(SnippetKind.RULE);
                        assertThat(defined.fields()).isEmpty();
                    });
        }

        @Test
        @DisplayName("redefining a rule returns Replaced, never a second Defined - the store's redefinition bookkeeping is "
                + "exercised, not bypassed")
        void redefiningARuleReturnsReplaced() {
            declarePerson();
            Outcome.Defined first = (Outcome.Defined) shell.execute("""
                    rule "adult"
                    when
                        $p : Person(age >= 18)
                    then
                    end
                    """).orElseThrow();

            Outcome second = shell.execute("""
                    rule "adult"
                    when
                        $p : Person(age >= 21)
                    then
                    end
                    """).orElseThrow();

            assertThat(second).isInstanceOfSatisfying(Outcome.Replaced.class, replaced -> {
                assertThat(replaced.name()).isEqualTo("adult");
                assertThat(replaced.previousSnippetId()).isEqualTo(first.snippetId());
                assertThat(replaced.snippetId()).isNotEqualTo(first.snippetId());
            });
        }

        @Test
        @DisplayName("a rule referencing an undeclared type is Rejected with a located "
                + "diagnostic, exactly as an unresolvable 'declare ... extends' is")
        void aRuleReferencingAnUndeclaredTypeIsRejected() {
            Optional<Outcome> result = shell.execute("""
                    rule "bad"
                    when
                        $v : Vehicle(speed > 100)
                    then
                    end
                    """);

            assertThat(result.orElseThrow()).isInstanceOf(Outcome.Rejected.class);
        }

        @Test
        @DisplayName("an anonymous rule is assigned a generated name it reports, never left "
                + "for the engine to default")
        void anAnonymousRuleGetsAGeneratedName() {
            declarePerson();

            Optional<Outcome> result = shell.execute("""
                    rule
                    when
                        $p : Person(age >= 18)
                    then
                    end
                    """);

            assertThat(result.orElseThrow()).isInstanceOfSatisfying(Outcome.Defined.class,
                    defined -> assertThat(defined.name()).matches("\\$anon\\$\\d+"));
        }

        @Test
        @DisplayName("a rule carrying agenda-group installs as an ordinary Defined when "
                + "no fact is live to carry over - the milestone plan's own D1: this used to be "
                + "accepted and confirmed by name, then crash the process at the next /fire; "
                + "now it is accepted and actually works")
        void aRuleCarryingAgendaGroupInstalls() {
            declarePerson();

            Optional<Outcome> result = shell.execute("""
                    rule "grouped"
                    agenda-group "validate"
                    when
                        $p : Person(age >= 18)
                    then
                    end
                    """);

            // No WorkingMemoryRefreshed wrapper: a session replacement did happen, but with no fact live
            // there is nothing for the author to be warned about (protecting information that
            // exists; zero facts carried over is not information worth a second line).
            assertThat(result.orElseThrow()).isInstanceOfSatisfying(Outcome.Defined.class,
                    defined -> assertThat(defined.name()).isEqualTo("grouped"));
            assertThat(shell.ruleBase().factType("Person").orElse(null)).isNotNull();
        }

        @Test
        @DisplayName("D2 closed: a matching fact already live when the grouped rule is "
                + "submitted still installs cleanly - the milestone plan's own measurement had "
                + "this throw inside the submission itself, not merely at /fire; the fact is "
                + "carried across the session replacement and counted in refiredEligibleCount")
        void aRuleCarryingAgendaGroupInstallsEvenWithAMatchingFactAlreadyLive() {
            declarePerson();
            shell.execute("/insert Person(name = \"Ann\", age = 30)");

            Optional<Outcome> result = shell.execute("""
                    rule "grouped"
                    agenda-group "validate"
                    when
                        $p : Person(age >= 18)
                    then
                    end
                    """);

            assertThat(result.orElseThrow()).isInstanceOfSatisfying(Outcome.WorkingMemoryRefreshed.class,
                    refreshed -> assertThat(refreshed.refiredEligibleCount()).isEqualTo(1));
            // The fact survives the session replacement, still addressable as $1 ("failure never
            // corrupts state", extended here to "a session swap never loses a fact's own
            // shell-level identity").
            assertThat(shell.ruleBase().session().getFactCount()).isEqualTo(1);
            assertThat(shell.execute("/fire").orElseThrow()).isInstanceOf(Outcome.RulesFired.class);
        }

        private void declarePerson() {
            shell.execute("""
                    declare Person
                        name : String
                        age  : int
                    end
                    """);
        }
    }

    @Nested
    @DisplayName("rule redefinition regression at the Shell level")
    class RuleRedefinitionRegression {

        @Test
        @DisplayName("redefining a rule with a different "
                + "consequence, then firing, runs the new consequence, not the old one's - "
                + "end to end through Shell.execute, not through RuleBase directly")
        void redefiningARuleRunsTheNewConsequenceNotTheOld() throws Exception {
            shell.execute("""
                    declare Person
                        name : String
                        age  : int
                        tag  : String
                    end
                    """);
            Class<?> personClassBeforeAnyRule = shell.ruleBase().factType("Person").orElse(null).getFactClass();

            FactType personType = shell.ruleBase().factType("Person").orElse(null);
            Object ann = personType.newInstance();
            personType.set(ann, "name", "Ann");
            personType.set(ann, "age", 30);
            var annHandle = shell.ruleBase().session().insert(ann);
            // A no-op fire, before any rule exists yet to match Ann.
            shell.ruleBase().session().fireAllRules();

            Outcome first = shell.execute("""
                    rule "adult"
                    when
                        $p : Person(age >= 18, tag == null)
                    then
                        modify($p) { setTag("first version") }
                    end
                    """).orElseThrow();
            assertThat(first).isInstanceOf(Outcome.Defined.class);

            Outcome second = shell.execute("""
                    rule "adult"
                    when
                        $p : Person(age >= 18, tag == null)
                    then
                        modify($p) { setTag("second version") }
                    end
                    """).orElseThrow();
            assertThat(second).isInstanceOf(Outcome.Replaced.class);

            shell.ruleBase().session().fireAllRules();

            assertThat(shell.ruleBase().factType("Person").orElse(null).getFactClass())
                    .as("redefining a rule must never regenerate the declared type")
                    .isSameAs(personClassBeforeAnyRule);
            assertThat(shell.ruleBase().session().getFactHandle(ann))
                    .as("the fact inserted before either rule existed must still be present, "
                            + "under the very same handle, not merely a same-shaped one")
                    .isEqualTo(annHandle);
            assertThat(shell.ruleBase().session().getFactCount()).isEqualTo(1);
            assertThat(personType.get(ann, "tag"))
                    .as("the new rule's consequence is what fires, not the replaced one's")
                    .isEqualTo("second version");
        }
    }

    @Nested
    @DisplayName("a fact inserted before any matching rule exists fires exactly once")
    class FactNeverFiredBeforeAMatchingRuleIsAdded {

        /**
         * Observes a firing by having the consequence {@code insert} a fresh marker fact, counted
         * afterward - not by {@code modify}-ing the matched fact itself. Found empirically (a
         * scratch spike, not committed) that {@code modify} is unsafe as an observation mechanism
         * for this exact defect: it invalidates every other pending tuple referencing the same fact
         * as a side effect, which silently cancels the second, duplicate activation before it can
         * fire - masking the very bug this test exists to catch. A rule name FQN-callback list (the
         * pattern
         * {@code RuleAttributeContractTest} uses) is not available here either: that pattern needs
         * the holding class to be {@code public} for the consequence compiler to see it, and this
         * class is package-private.
         */
        @Test
        @DisplayName("/insert, then define the first rule able "
                + "to match it, then fire - exactly one match, not two")
        void insertThenMatchingRuleThenFireMatchesExactlyOnce() {
            declarePerson();
            shell.execute("""
                    declare Fired
                    end
                    """);
            shell.execute("/insert Person(name = \"Ann\", age = 30)");

            shell.execute("""
                    rule "adult"
                    when
                        $p : Person(age >= 18)
                    then
                        insert(new Fired());
                    end
                    """);

            shell.ruleBase().session().fireAllRules();

            assertThat(countFactsOfType("Fired")).isEqualTo(1);
        }

        @Test
        @DisplayName("installing an unrelated rule neither fires an already-pending activation nor double-counts its own "
                + "first match - the unconditional flush closed the second half, which had been accepted as a permanent "
                + "residual cost")
        void installingAnUnrelatedRuleDoesNotFireAnAlreadyPendingActivation() {
            shell.execute("""
                    declare Order
                    end
                    """);
            shell.execute("""
                    declare OrderFired
                    end
                    """);
            shell.execute("""
                    rule "orderRule"
                    when
                        Order()
                    then
                        insert(new OrderFired());
                    end
                    """);
            shell.execute("/insert Order()");
            // "orderRule" now has a genuine pending activation the user has not asked to
            // fire yet.

            declarePerson();
            shell.execute("""
                    declare Fired
                    end
                    """);
            shell.execute("/insert Person(name = \"Ann\", age = 30)");
            shell.execute("""
                    rule "adult"
                    when
                        $p : Person(age >= 18)
                    then
                        insert(new Fired());
                    end
                    """);

            assertThat(countFactsOfType("OrderFired"))
                    .as("installing 'adult' must not have silently fired 'orderRule''s "
                            + "pending activation before the user ever typed /fire - the "
                            + "invariant this test exists to protect, unconditionally")
                    .isZero();

            shell.ruleBase().session().fireAllRules();

            assertThat(countFactsOfType("OrderFired")).isEqualTo(1);
            assertThat(countFactsOfType("Fired"))
                    .as("2 used to be accepted here as a permanent residual gap: a live Order fact "
                            + "already matched an existing rule, so Shell.safeToPrimeUnconditionally "
                            + "skipped priming for safety and 'adult' - an entirely unrelated "
                            + "rule - double-counted its own first match. The gap existed only "
                            + "because priming used an unbounded fireAllRules(), which genuinely "
                            + "can fire what nobody asked for and so had to be gated. A bound-0 "
                            + "flush cannot fire anything, needs no gate, and closes the double match here "
                            + "too - both invariants hold at once now, not one at the other's "
                            + "expense")
                    .isEqualTo(1);
        }

        private long countFactsOfType(String typeName) {
            return shell.ruleBase().session().getObjects().stream()
                    .filter(shell.ruleBase().factType(typeName).orElse(null).getFactClass()::isInstance)
                    .count();
        }

        private void declarePerson() {
            shell.execute("""
                    declare Person
                        name : String
                        age  : int
                    end
                    """);
        }
    }

    @Nested
    @DisplayName("buffering")
    class Buffering {

        @Test
        @DisplayName("/cancel discards a pending snippet and reports it, with no exception "
                + "and no Defined ever produced for it")
        void cancelDiscardsThePendingSnippet() {
            assertThat(shell.execute("declare Person")).isEmpty();

            Optional<Outcome> result = shell.execute("/cancel");

            assertThat(result.orElseThrow()).isInstanceOf(Outcome.NoOp.class);
            assertThat(shell.ruleBase().factType("Person").orElse(null)).isNull();
        }

        @Test
        @DisplayName("the buffer can start a fresh snippet immediately after a cancel")
        void aFreshSnippetCanStartRightAfterACancel() {
            shell.execute("declare Person");
            shell.execute("/cancel");

            assertThat(shell.execute("declare Person")).isEmpty();
            assertThat(shell.execute("    name : String")).isEmpty();
            Optional<Outcome> result = shell.execute("end");

            assertThat(result.orElseThrow()).isInstanceOf(Outcome.Defined.class);
        }

        @Test
        @DisplayName("a command other than /cancel while a snippet is pending is refused, and "
                + "the buffer survives to complete normally afterward")
        void anUnrelatedCommandIsRefusedAndTheBufferSurvives() {
            assertThat(shell.execute("declare Person")).isEmpty();

            Optional<Outcome> refusal = shell.execute("/list");
            assertThat(refusal.orElseThrow()).isInstanceOf(Outcome.NoOp.class);

            assertThat(shell.execute("    name : String")).as("the buffer was preserved").isEmpty();
            assertThat(shell.execute("end").orElseThrow()).isInstanceOf(Outcome.Defined.class);
        }
    }

    @Nested
    @DisplayName("comments, blank lines and package declarations")
    class CommentsAndBlankLines {

        @Test
        @DisplayName("a // comment mid-snippet is appended to the buffer, not refused as a "
                + "command - the milestone plan's own reproduced defect, callout 7")
        void aLineCommentInsideAPendingSnippetSurvivesIntoTheStoredSource() {
            declarePerson();
            assertThat(shell.execute("rule \"adult\"")).isEmpty();
            assertThat(shell.execute("when")).isEmpty();
            assertThat(shell.execute("    // only adults may fire")).as("appended, not refused").isEmpty();
            assertThat(shell.execute("    $p : Person(age >= 18)")).isEmpty();
            assertThat(shell.execute("then")).isEmpty();
            assertThat(shell.execute("end").orElseThrow()).isInstanceOf(Outcome.Defined.class);

            Outcome.SnippetShown shown = (Outcome.SnippetShown) shell.execute("/list 2").orElseThrow();
            assertThat(shown.source()).contains("// only adults may fire");
        }

        @Test
        @DisplayName("a /* block comment opener mid-snippet is also appended, not refused")
        void aBlockCommentOpenerInsideAPendingSnippetSurvives() {
            declarePerson();
            assertThat(shell.execute("rule \"adult\"")).isEmpty();
            assertThat(shell.execute("when")).isEmpty();
            assertThat(shell.execute("    /* only adults may fire */")).isEmpty();
            assertThat(shell.execute("    $p : Person(age >= 18)")).isEmpty();
            assertThat(shell.execute("then")).isEmpty();
            assertThat(shell.execute("end").orElseThrow()).isInstanceOf(Outcome.Defined.class);

            Outcome.SnippetShown shown = (Outcome.SnippetShown) shell.execute("/list 2").orElseThrow();
            assertThat(shown.source()).contains("/* only adults may fire */");
        }

        @Test
        @DisplayName("a genuine command mid-snippet is still refused - the comment fix "
                + "narrows the guard, it does not remove it")
        void aGenuineCommandMidSnippetIsStillRefused() {
            assertThat(shell.execute("declare Person")).isEmpty();

            Outcome refusal = shell.execute("/list").orElseThrow();

            assertThat(refusal).isInstanceOf(Outcome.NoOp.class);
            assertThat(shell.execute("    name : String")).isEmpty();
            assertThat(shell.execute("end").orElseThrow()).isInstanceOf(Outcome.Defined.class);
        }

        @Test
        @DisplayName("a top-level // or # comment and a blank line are all silently skipped - not "
                + "NotADefinition, the prior behavior")
        void topLevelSkippableLinesProduceNoOutcome() {
            assertThat(shell.execute("// a note to self")).isEmpty();
            assertThat(shell.execute("# also a note")).isEmpty();
            assertThat(shell.execute("")).isEmpty();
            assertThat(shell.execute("   ")).isEmpty();
        }

        @Test
        @DisplayName("a package line is installed as a wildcard import of that package")
        void aPackageLineIsAWildcardImport() {
            assertThat(shell.execute("package com.acme;").orElseThrow()).isInstanceOfSatisfying(
                    Outcome.Imported.class, imported -> assertThat(imported.fullyQualifiedName()).isEqualTo("com.acme.*"));
            assertThat(shell.execute("package com.acme").orElseThrow())
                    .as("trailing ; optional, and the same package again re-imports rather than adding a second")
                    .isInstanceOf(Outcome.Reimported.class);
        }

        @Test
        @DisplayName("a package line does not become this session's package")
        void aPackageLineIsNotInstalledAsThePackage() {
            shell.execute("package com.acme;");

            assertThat(shell.execute("declare Person")).isEmpty();
            assertThat(shell.execute("    age : int")).isEmpty();
            assertThat(shell.execute("end").orElseThrow()).isInstanceOf(Outcome.Defined.class);
        }

        @Test
        @DisplayName("a line that merely mentions \"package\" without leading it is not skipped")
        void aLineMerelyMentioningPackageIsUnaffected() {
            Outcome outcome = shell.execute("not a package declaration").orElseThrow();

            assertThat(outcome).isInstanceOf(Outcome.NotADefinition.class);
        }

        private void declarePerson() {
            shell.execute("declare Person");
            shell.execute("    age : int");
            shell.execute("end");
        }
    }

    @Nested
    @DisplayName("command dispatch through CommandRegistry")
    class CommandDispatch {

        @Test
        @DisplayName("a registered command's execute is reached, "
                + "not the 'not implemented' fallback")
        void aRegisteredCommandIsReached() {
            RecordingCommand insert = new RecordingCommand("insert");
            Shell registryShell = new Shell(new CommandRegistry(List.of(insert)));
            try {
                Optional<Outcome> result = registryShell.execute("/insert Person(name = \"Ann\")");

                assertThat(result.orElseThrow()).isInstanceOfSatisfying(Outcome.NoOp.class,
                        noOp -> assertThat(noOp.explanation())
                                .isEqualTo("executed insert with [Person(name = \"Ann\")]"));
            } finally {
                registryShell.close();
            }
        }

        @Test
        @DisplayName("a command with no registry entry returns UnknownCommand naming it, never throws (stale since /query "
                + "shipped for real - this probe used to name /query itself, which now exercises QueryCommand's own "
                + "argument validation, not this path at all)")
        void anUnregisteredCommandIsANamedUnknownCommand() {
            Optional<Outcome> result = shell.execute("/frobnicate");

            assertThat(result.orElseThrow()).isInstanceOfSatisfying(Outcome.UnknownCommand.class,
                    unknown -> assertThat(unknown.attempted()).isEqualTo("frobnicate"));
        }

        private record RecordingCommand(String name) implements ShellCommand {

            @Override
            public String syntax() {
                return "/" + name + " <arguments>";
            }

            @Override
            public String help() {
                return "stub command " + name;
            }

            @Override
            public String topic() {
                return "Test";
            }

            @Override
            public String example() {
                return "/" + name + " example";
            }

            @Override
            public Outcome execute(String arguments) {
                return new Outcome.NoOp("executed " + name + " with [" + arguments + "]");
            }
        }
    }

    @Nested
    @DisplayName("/help end to end")
    class Help {

        @Test
        @DisplayName("/help lists every registered command, help among them")
        void helpListsEveryRegisteredCommand() {
            Optional<Outcome> result = shell.execute("/help");

            assertThat(result.orElseThrow()).isInstanceOfSatisfying(Outcome.CommandsListed.class,
                    listed -> assertThat(listed.commands()).extracting(Outcome.CommandSummary::name)
                            .contains("help", "insert", "facts", "fire", "query", "delete", "update"));
        }

        @Test
        @DisplayName("milestone DoD: every command the real registry holds appears in /help's "
                + "own output - generated from CommandRegistry, never a hand-maintained "
                + "subset that could ship a future command undocumented")
        void everyRegisteredCommandAppearsInHelpsOutput() {
            Optional<Outcome> result = shell.execute("/help");

            List<String> listedNames = ((Outcome.CommandsListed) result.orElseThrow()).commands().stream()
                    .map(Outcome.CommandSummary::name).toList();
            List<String> registeredNames = shell.commandRegistry().all().stream()
                    .map(ShellCommand::name).toList();

            assertThat(listedNames).containsExactlyInAnyOrderElementsOf(registeredNames);
        }

        @Test
        @DisplayName("/help insert shows insert's full syntax, help text and an example")
        void helpForOneCommandShowsSyntaxHelpAndExample() {
            Optional<Outcome> result = shell.execute("/help insert");

            assertThat(result.orElseThrow()).isInstanceOfSatisfying(Outcome.CommandDetailed.class, detailed -> {
                assertThat(detailed.name()).isEqualTo("insert");
                assertThat(detailed.syntax()).isEqualTo("/insert [--force] [--wait <duration|forever>] <value>[; <value>]");
                assertThat(detailed.example()).isNotBlank();
            });
        }

        @Test
        @DisplayName("an unrecognized command is reported as unknown, never as 'not implemented' "
                + "(closes the milestone plan's own reproduced defect)")
        void unrecognizedCommandIsReportedAsUnknown() {
            Optional<Outcome> result = shell.execute("/nonsense");

            assertThat(result.orElseThrow()).isInstanceOfSatisfying(Outcome.UnknownCommand.class,
                    unknown -> assertThat(unknown.attempted()).isEqualTo("nonsense"));
        }

        @Test
        @DisplayName("a one-edit typo of a real command name is suggested")
        void aTypoOfARealCommandIsSuggested() {
            Optional<Outcome> result = shell.execute("/hlep");

            assertThat(result.orElseThrow()).isInstanceOfSatisfying(Outcome.UnknownCommand.class,
                    unknown -> assertThat(unknown.suggestions()).contains("help"));
        }

        @Test
        @DisplayName("/help and an unknown command never touch the session")
        void helpAndUnknownCommandLeaveTheSessionUntouched() {
            shell.execute("/help");
            shell.execute("/nonsense");

            assertThat(shell.ruleBase().session().getFactCount()).isZero();
        }

        @Test
        @DisplayName("/help lists commands grouped by topic in the epic order the story index uses: Session Lifecycle, "
                + "then Working Memory, then Querying, then Introspection and Persistence, which /list opens")
        void helpGroupsCommandsInEpicOrder() {
            Optional<Outcome> result = shell.execute("/help");

            List<String> topicsInOrder = ((Outcome.CommandsListed) result.orElseThrow()).commands().stream()
                    .map(Outcome.CommandSummary::topic).distinct().toList();

            // /eval's own topic is inserted, "Defining the Rule Base" (Epic B), right after Session
            // Lifecycle (Epic A) and ahead of Working Memory (Epic C) - Epic order.
            assertThat(topicsInOrder).containsExactly(
                    "Session Lifecycle", "Defining the Rule Base", "Working Memory", "Querying",
                    "Introspection and Persistence");
        }
    }

    @Nested
    @DisplayName("/list end to end")
    class ListSnippets {

        @Test
        @DisplayName("/list after one declare and one rule "
                + "returns both, active, in id order")
        void listReturnsBothSnippetsActiveInIdOrder() {
            shell.execute("declare Person\n    name : String\nend");
            shell.execute("rule \"adult\"\nwhen\n    Person()\nthen\nend");

            Optional<Outcome> result = shell.execute("/list");

            assertThat(result.orElseThrow()).isInstanceOfSatisfying(Outcome.SnippetsListed.class, listed -> {
                assertThat(listed.snippets()).extracting(Outcome.SnippetSummary::id).containsExactly(1, 2);
                assertThat(listed.snippets()).extracting(Outcome.SnippetSummary::status)
                        .containsOnly(SnippetStatus.ACTIVE);
            });
        }

        @Test
        @DisplayName("/list on an empty session reports nothing is defined")
        void listOnAnEmptySessionReportsNothingIsDefined() {
            Optional<Outcome> result = shell.execute("/list");

            assertThat(result.orElseThrow()).isEqualTo(new Outcome.SnippetsListed(List.of()));
        }

        @Test
        @DisplayName("/list --all shows a superseded snippet as OVERWRITTEN and its "
                + "replacement as ACTIVE")
        void listAllShowsOverwrittenAndActive() {
            shell.execute("declare Person\n    name : String\nend");
            shell.execute("declare Person\n    name : String\n    age : int\nend");

            Optional<Outcome> result = shell.execute("/list --all");

            assertThat(result.orElseThrow()).isInstanceOfSatisfying(Outcome.SnippetsListed.class,
                    listed -> assertThat(listed.snippets()).extracting(Outcome.SnippetSummary::status)
                            .containsExactly(SnippetStatus.OVERWRITTEN, SnippetStatus.ACTIVE));
        }

        @Test
        @DisplayName("/list rules returns only the rule; /list types returns only the "
                + "declaration - pinning the types-not-declares amendment end to end")
        void listFiltersByKindIncludingTypesNotDeclares() {
            shell.execute("declare Person\n    name : String\nend");
            shell.execute("rule \"adult\"\nwhen\n    Person()\nthen\nend");

            Optional<Outcome> rules = shell.execute("/list rules");
            Optional<Outcome> types = shell.execute("/list types");

            assertThat(rules.orElseThrow()).isInstanceOfSatisfying(Outcome.SnippetsListed.class,
                    listed -> assertThat(listed.snippets()).extracting(Outcome.SnippetSummary::kind)
                            .containsExactly(SnippetKind.RULE));
            assertThat(types.orElseThrow()).isInstanceOfSatisfying(Outcome.SnippetsListed.class,
                    listed -> assertThat(listed.snippets()).extracting(Outcome.SnippetSummary::kind)
                            .containsExactly(SnippetKind.DECLARE));
        }

        @Test
        @DisplayName("/list <id> returns the exact verbatim source of that snippet")
        void listByIdReturnsExactVerbatimSource() {
            String secondSnippet = "rule \"adult\"\nwhen\n    Person()\nthen\nend";
            shell.execute("declare Person\n    name : String\nend");
            shell.execute(secondSnippet);

            Optional<Outcome> result = shell.execute("/list 2");

            assertThat(result.orElseThrow()).isInstanceOfSatisfying(Outcome.SnippetShown.class, shown -> {
                assertThat(shown.id()).isEqualTo(2);
                assertThat(shown.source()).isEqualTo(secondSnippet);
            });
        }

        @Test
        @DisplayName("/list <id> for an id never assigned is a NoOp naming it, never a thrown exception")
        void listByUnknownIdIsANamedNoOp() {
            Optional<Outcome> result = shell.execute("/list 99");

            assertThat(result.orElseThrow()).isInstanceOfSatisfying(Outcome.NoOp.class,
                    noOp -> assertThat(noOp.explanation()).contains("99"));
        }

        @Test
        @DisplayName("no /list invocation ever mutates the session")
        void listNeverMutatesTheSession() {
            shell.execute("declare Person\n    name : String\nend");
            shell.execute("/list");
            shell.execute("/list --all");
            shell.execute("/list types");
            shell.execute("/list 1");
            shell.execute("/list 99");

            assertThat(shell.ruleBase().session().getFactCount()).isZero();
            assertThat(shell.ruleBase().factType("Person").orElse(null)).isNotNull();
        }
    }

    @Nested
    @DisplayName("/rules, /types end to end")
    class InspectRuleBase {

        @Test
        @DisplayName("/rules reports zero queries, functions, globals and imports through the same counting path that will "
                + "report them once those constructs ship, never a hardcoded DECLARE/RULE pair, and /list types finds "
                + "nothing for a kind that has never been installed")
        void rulesAndListAreKindAgnostic() {
            shell.execute("declare Person\n    age : int\nend");

            Outcome.RulesOverview overview =
                    (Outcome.RulesOverview) shell.execute("/rules").orElseThrow();
            assertThat(overview.queryCount()).isZero();
            assertThat(overview.functionCount()).isZero();
            assertThat(overview.globalCount()).isZero();
            assertThat(overview.importCount()).isZero();

            Optional<Outcome> queries = shell.execute("/list queries");
            assertThat(queries.orElseThrow()).isEqualTo(new Outcome.SnippetsListed(List.of()));
        }

        @Test
        @DisplayName("/rules after one salient rule and one "
                + "plain rule returns both, each naming its own snippet id")
        void rulesReturnsBothNamingSnippetId() {
            shell.execute("declare Person\n    age : int\nend");
            shell.execute("rule \"adult\"\n    salience 10\nwhen\n    Person(age >= 18)\nthen\nend");
            shell.execute("rule \"plain\"\nwhen\n    Person()\nthen\nend");

            Optional<Outcome> result = shell.execute("/rules");

            assertThat(result.orElseThrow()).isInstanceOfSatisfying(Outcome.RulesOverview.class, overview -> {
                assertThat(overview.rules()).extracting(Outcome.RuleSummary::name)
                        .containsExactly("adult", "plain");
                assertThat(overview.rules()).extracting(Outcome.RuleSummary::snippetId)
                        .containsExactly(2, 3);
                assertThat(overview.typeCount()).isEqualTo(1);
            });
        }

        /**
         * "An explicit agenda group shows correctly" was this test's other half once: unreachable
         * through {@code Shell} any more, since {@code RuleBase .checkAgendaGroupAttribute} now
         * refuses such a rule at submission - there is no rule for {@code /rules} to ever show one
         * for. {@code RuleBaseInspectorTest}'s own equivalent case still proves {@code
         * RuleBaseInspector} reads the field correctly, one layer below the guard, through a raw
         * {@code SessionFixture}.
         */
        @Test
        @DisplayName("/rules plain reports empty for its agenda group, never the engine's own "
                + "default literal")
        void rulesDetailReportsEmptyAgendaGroupForAnOrdinaryRule() {
            shell.execute("declare Person\n    age : int\nend");
            shell.execute("rule \"plain\"\nwhen\n    Person()\nthen\nend");

            Optional<Outcome> result = shell.execute("/rules plain");

            assertThat(result.orElseThrow()).isInstanceOfSatisfying(Outcome.RuleDetailShown.class,
                    detail -> assertThat(detail.agendaGroup()).isNull());
        }

        @Test
        @DisplayName("/rules nonexistent is a NoOp, never a thrown exception")
        void rulesForAnUnknownNameIsANamedNoOp() {
            Optional<Outcome> result = shell.execute("/rules nonexistent");

            assertThat(result.orElseThrow()).isInstanceOfSatisfying(Outcome.NoOp.class,
                    noOp -> assertThat(noOp.explanation()).contains("nonexistent"));
        }

        @Test
        @DisplayName("/types after two declares lists both, each with its own fields, "
                + "origin declared")
        void typesListsBothDeclarationsWithFieldsAndOrigin() {
            shell.execute("declare Person\n    name : String\n    age : int\nend");
            shell.execute("declare Order\n    ref : String\nend");

            Optional<Outcome> result = shell.execute("/types");

            assertThat(result.orElseThrow()).isInstanceOfSatisfying(Outcome.TypesListed.class, listed -> {
                // Sorted by name (RuleBaseInspector's own finding: KiePackage.getFactTypes()
                // does not preserve declaration order), not declaration order.
                assertThat(listed.types()).extracting(Outcome.TypeSummary::name)
                        .containsExactly("Order", "Person");
                assertThat(listed.types()).extracting(Outcome.TypeSummary::origin)
                        .containsOnly(Outcome.TypeOrigin.DECLARED);
                Outcome.TypeSummary person = listed.types().stream()
                        .filter(t -> t.name().equals("Person")).findFirst().orElseThrow();
                assertThat(person.fields()).extracting(Outcome.FieldSpec::name)
                        .containsExactly("name", "age");
            });
        }

        @Test
        @DisplayName("/types anything is a NoOp naming that no argument is supported yet")
        void typesWithAnArgumentIsANamedNoOp() {
            Optional<Outcome> result = shell.execute("/types anything");

            assertThat(result.orElseThrow()).isInstanceOf(Outcome.NoOp.class);
        }

        @Test
        @DisplayName("neither /rules nor /types ever mutates the session")
        void neitherCommandMutatesTheSession() {
            shell.execute("declare Person\n    age : int\nend");
            shell.execute("rule \"adult\"\nwhen\n    Person(age >= 18)\nthen\nend");

            shell.execute("/rules");
            shell.execute("/rules adult");
            shell.execute("/rules nonexistent");
            shell.execute("/types");

            assertThat(shell.ruleBase().session().getFactCount()).isZero();
            assertThat(shell.ruleBase().factType("Person").orElse(null)).isNotNull();
        }
    }

    @Nested
    @DisplayName("factsOfType/retractByIds split")
    class FactsOfTypeAndRetractByIds {

        @Test
        @DisplayName("factsOfType reads and renders without "
                + "retracting anything")
        void factsOfTypeReadsWithoutRetracting() {
            shell.execute("declare Person\n    name : String\n    age : int\nend");
            shell.execute("/insert Person(name = \"Ann\", age = 30)");

            List<Outcome.FactRow> rows = shell.factsOfType("Person");

            assertThat(rows).extracting(Outcome.FactRow::handleId).containsExactly(1);
            assertThat(shell.ruleBase().session().getFactCount()).isEqualTo(1);
            assertThat(shell.execute("/facts $1").orElseThrow()).isInstanceOf(Outcome.FactInspected.class);
        }

        @Test
        @DisplayName("retractByIds retracts exactly the ids given, without re-reading fields")
        void retractByIdsRetractsExactlyTheIdsGiven() {
            shell.execute("declare Person\n    name : String\n    age : int\nend");
            shell.execute("/insert Person(name = \"Ann\", age = 30)");
            shell.execute("/insert Person(name = \"Bob\", age = 12)");

            shell.retractByIds(List.of(1));

            assertThat(shell.ruleBase().session().getFactCount()).isEqualTo(1);
            assertThat(shell.execute("/facts $2").orElseThrow()).isInstanceOf(Outcome.FactInspected.class);
        }

        @Test
        @DisplayName("retractByIds on an id that resolves to nothing is a no-op, never a "
                + "thrown exception")
        void retractByIdsOnAnUnknownIdIsANoOp() {
            assertThatCode(() -> shell.retractByIds(List.of(99))).doesNotThrowAnyException();
        }

        @Test
        @DisplayName("the refactor changes nothing observable: redeclaring a type with facts "
                + "present still retracts them exactly as before")
        void redeclarationStillRetractsFactsAfterTheRefactor() {
            shell.execute("declare Person\n    name : String\nend");
            shell.execute("/insert Person(name = \"Ann\")");

            Optional<Outcome> result = shell.execute("declare Person\n    name : String\n    age : int\nend");

            assertThat(result.orElseThrow()).isInstanceOfSatisfying(Outcome.TypeRedefined.class,
                    redefined -> assertThat(redefined.retracted()).hasSize(1));
            assertThat(shell.ruleBase().session().getFactCount()).isZero();
        }
    }

    @Nested
    @DisplayName("/drop end to end")
    class DropSnippet {

        @Test
        @DisplayName("/drop <id> for a rule reports Dropped, "
                + "and it no longer appears in /rules")
        void dropByIdForARuleReportsDroppedAndItNoLongerAppearsInRules() {
            shell.execute("declare Person\n    age : int\nend");
            shell.execute("rule \"adult\"\nwhen\n    Person(age >= 18)\nthen\nend");

            Optional<Outcome> result = shell.execute("/drop 2");

            assertThat(result.orElseThrow()).isInstanceOfSatisfying(Outcome.Dropped.class, dropped -> {
                assertThat(dropped.snippetId()).isEqualTo(2);
                assertThat(dropped.kind()).isEqualTo(SnippetKind.RULE);
                assertThat(dropped.retracted()).isEmpty();
            });
            assertThat(((Outcome.RulesOverview) shell.execute("/rules").orElseThrow()).rules()).isEmpty();
        }

        @Test
        @DisplayName("/drop rule \"adult\" and /drop query adults both resolve by kind and name")
        void dropByKindAndNameResolvesCorrectly() {
            shell.execute("declare Person\n    age : int\nend");
            shell.execute("rule \"adult\"\nwhen\n    Person(age >= 18)\nthen\nend");

            Optional<Outcome> result = shell.execute("/drop rule \"adult\"");

            assertThat(result.orElseThrow()).isInstanceOfSatisfying(Outcome.Dropped.class,
                    dropped -> assertThat(dropped.name()).isEqualTo("adult"));

            Optional<Outcome> unknownQuery = shell.execute("/drop query adults");
            assertThat(unknownQuery.orElseThrow()).isInstanceOf(Outcome.DropRefused.class);
        }

        @Test
        @DisplayName("dropping a type with live facts asks for confirmation, naming them, "
                + "and touches nothing until answered")
        void dropWithLiveFactsAsksForConfirmation() {
            shell.execute("declare Person\n    name : String\n    age : int\nend");
            shell.execute("/insert Person(name = \"Ann\", age = 30)");
            shell.execute("/insert Person(name = \"Bob\", age = 12)");

            Optional<Outcome> result = shell.execute("/drop 1");

            assertThat(result.orElseThrow()).isInstanceOfSatisfying(Outcome.ConfirmationRequired.class,
                    confirmation -> assertThat(confirmation.affectedFacts()).hasSize(2));
            assertThat(shell.ruleBase().session().getFactCount()).isEqualTo(2);
            assertThat(shell.ruleBase().factType("Person").orElse(null)).isNotNull();
        }

        @Test
        @DisplayName("answering yes retracts the facts, drops the type, and reports Dropped "
                + "with both facts listed as retracted")
        void answeringYesRetractsFactsAndDropsTheType() {
            shell.execute("declare Person\n    name : String\n    age : int\nend");
            shell.execute("/insert Person(name = \"Ann\", age = 30)");
            shell.execute("/drop 1");

            Optional<Outcome> result = shell.execute("yes");

            assertThat(result.orElseThrow()).isInstanceOfSatisfying(Outcome.Dropped.class,
                    dropped -> assertThat(dropped.retracted()).hasSize(1));
            assertThat(shell.ruleBase().session().getFactCount()).isZero();
            assertThat(shell.ruleBase().factType("Person").orElse(null)).isNull();
        }

        @Test
        @DisplayName("milestone DoD: after a forced drop of a type with live facts, /facts "
                + "reports no facts - never a dangling fact silently shown with fewer fields "
                + "than it has (the milestone plan's own 'orphans' risk)")
        void afterAForcedDropFactsReportsNoFactsNeverADanglingStrippedOne() {
            shell.execute("declare Person\n    name : String\n    age : int\nend");
            shell.execute("/insert Person(name = \"Ann\", age = 30)");

            shell.execute("/drop 1 --force");
            Optional<Outcome> facts = shell.execute("/facts");

            assertThat(facts.orElseThrow()).isInstanceOfSatisfying(Outcome.FactsListed.class,
                    listed -> assertThat(listed.rows()).isEmpty());
        }

        @Test
        @DisplayName("answering no, and separately /cancel, leaves the type, its facts and "
                + "the snippet store completely unchanged")
        void answeringNoOrCancelLeavesEverythingUnchanged() {
            shell.execute("declare Person\n    name : String\nend");
            shell.execute("/insert Person(name = \"Ann\")");
            shell.execute("/drop 1");

            Optional<Outcome> result = shell.execute("no");

            assertThat(result.orElseThrow()).isInstanceOfSatisfying(Outcome.NoOp.class,
                    noOp -> assertThat(noOp.explanation()).contains("Cancelled"));
            assertThat(shell.ruleBase().session().getFactCount()).isEqualTo(1);
            assertThat(shell.ruleBase().factType("Person").orElse(null)).isNotNull();

            shell.execute("/drop 1");
            Optional<Outcome> cancelled = shell.execute("/cancel");
            assertThat(cancelled.orElseThrow()).isInstanceOfSatisfying(Outcome.NoOp.class,
                    noOp -> assertThat(noOp.explanation()).contains("Cancelled"));
            assertThat(shell.ruleBase().session().getFactCount()).isEqualTo(1);
        }

        @Test
        @DisplayName("--force skips the confirmation and reports the same Dropped a "
                + "confirmed yes would have")
        void forceSkipsConfirmation() {
            shell.execute("declare Person\n    name : String\nend");
            shell.execute("/insert Person(name = \"Ann\")");

            Optional<Outcome> result = shell.execute("/drop 1 --force");

            assertThat(result.orElseThrow()).isInstanceOfSatisfying(Outcome.Dropped.class,
                    dropped -> assertThat(dropped.retracted()).hasSize(1));
            assertThat(shell.ruleBase().session().getFactCount()).isZero();
        }

        @Test
        @DisplayName("dropping a type a rule still references is refused, naming the rule "
                + "and its snippet id, and nothing is affected")
        void dropOfATypeARuleReferencesIsRefused() {
            shell.execute("declare Person\n    age : int\nend");
            shell.execute("rule \"adult\"\nwhen\n    Person(age >= 18)\nthen\nend");

            Optional<Outcome> result = shell.execute("/drop 1");

            assertThat(result.orElseThrow()).isInstanceOfSatisfying(Outcome.DropRefused.class, refused -> {
                assertThat(refused.target()).isEqualTo("Person");
                assertThat(refused.reason()).contains("adult").contains("snippet 2");
            });
            assertThat(shell.ruleBase().factType("Person").orElse(null)).isNotNull();
            assertThat(((Outcome.RulesOverview) shell.execute("/rules").orElseThrow()).rules()).hasSize(1);
        }

        @Test
        @DisplayName("--force on a type both referenced by a rule and holding live facts is "
                + "still refused - force only ever skips the confirmation, never the "
                + "engine's own dependency check")
        void forceDoesNotOverrideTheDependencyRefusal() {
            shell.execute("declare Person\n    age : int\nend");
            shell.execute("rule \"adult\"\nwhen\n    Person(age >= 18)\nthen\nend");
            shell.execute("/insert Person(age = 30)");

            Optional<Outcome> result = shell.execute("/drop 1 --force");

            assertThat(result.orElseThrow()).isInstanceOf(Outcome.DropRefused.class);
            assertThat(shell.ruleBase().session().getFactCount()).isEqualTo(1);
            assertThat(shell.ruleBase().factType("Person").orElse(null)).isNotNull();
        }

        @Test
        @DisplayName("/drop 99 and /drop rule \"nonexistent\" are both DropRefused naming "
                + "no such snippet, never a thrown exception")
        void unknownTargetsAreRefusedNeverThrown() {
            Optional<Outcome> byId = shell.execute("/drop 99");
            Optional<Outcome> byName = shell.execute("/drop rule \"nonexistent\"");

            assertThat(byId.orElseThrow()).isInstanceOfSatisfying(Outcome.DropRefused.class,
                    refused -> assertThat(refused.reason()).contains("no such snippet"));
            assertThat(byName.orElseThrow()).isInstanceOfSatisfying(Outcome.DropRefused.class,
                    refused -> assertThat(refused.reason()).contains("no such snippet"));
        }

        @Test
        @DisplayName("dropping a global no active rule or query "
                + "references is genuinely removed - not merely marked dropped while every "
                + "dependent's own embedded copy keeps it working")
        void dropOfAnUnreferencedGlobalRemovesItGenuinely() {
            shell.execute("global java.util.List auditLog");

            Optional<Outcome> result = shell.execute("/drop global auditLog");

            assertThat(result.orElseThrow()).isInstanceOf(Outcome.Dropped.class);
            assertThat(shell.execute("/globals").orElseThrow())
                    .isEqualTo(new Outcome.GlobalsListed(List.of()));
            // A rule referencing the name afterward is rejected exactly as an undeclared
            // global always is - proof the declaration is genuinely gone, not merely hidden.
            Optional<Outcome> rule = shell.execute("""
                    rule "audit"
                    when
                    then
                        auditLog.add("x");
                    end
                    """);
            assertThat(rule.orElseThrow()).isInstanceOf(Outcome.Rejected.class);
        }

        @Test
        @DisplayName("/rules' own summary line agrees with /globals about a "
                + "dropped global - both must say it is gone, not just one of the two")
        void rulesOverviewAgreesWithGlobalsAboutADroppedGlobal() {
            shell.execute("global java.util.List auditLog");
            shell.execute("declare Person\n    name : String\nend");

            shell.execute("/drop global auditLog");
            Outcome overview = shell.execute("/rules").orElseThrow();

            assertThat(shell.execute("/globals").orElseThrow())
                    .isEqualTo(new Outcome.GlobalsListed(List.of()));
            assertThat(overview).isInstanceOfSatisfying(Outcome.RulesOverview.class,
                    o -> assertThat(o.globalCount())
                            .as("KiePackage.getGlobalVariables() still lists the dropped "
                                    + "name, which is sticky - this count must not "
                                    + "trust it directly")
                            .isZero());
        }

        @Test
        @DisplayName("/global <name> = <expr> against a dropped global is "
                + "refused exactly as an undeclared one is, never a clean assignment that "
                + "reaches nothing")
        void globalAssignmentAgainstADroppedGlobalIsRefused() {
            shell.execute("global java.util.List auditLog");
            shell.execute("/drop global auditLog");

            Optional<Outcome> result = shell.execute("/global auditLog = new java.util.ArrayList()");

            assertThat(result.orElseThrow())
                    .as("setGlobal alone cannot tell this apart from a live global - "
                            + "KiePackage still lists the name - so a clean "
                            + "GlobalAssigned would silently reach nothing")
                    .isInstanceOf(Outcome.Rejected.class);
            assertThat(shell.execute("/globals").orElseThrow())
                    .isEqualTo(new Outcome.GlobalsListed(List.of()));
        }

        @Test
        @DisplayName("dropping a global a rule still references is "
                + "refused, naming the rule and its snippet id, and nothing changes")
        void dropOfAGlobalARuleStillReferencesIsRefused() {
            shell.execute("declare Person\n    name : String\nend");
            shell.execute("global java.util.List auditLog");
            Outcome.Defined rule = (Outcome.Defined) shell.execute("""
                    rule "audit"
                    when
                        $p : Person()
                    then
                        auditLog.add($p);
                    end
                    """).orElseThrow();

            Optional<Outcome> result = shell.execute("/drop global auditLog");

            assertThat(result.orElseThrow()).isInstanceOfSatisfying(Outcome.DropRefused.class, refused -> {
                assertThat(refused.target()).isEqualTo("auditLog");
                assertThat(refused.reason()).contains("audit").contains("snippet " + rule.snippetId());
            });
            // Nothing changed: the global is still declared, the rule still installed, and
            // the dependency still genuinely works.
            assertThat(shell.execute("/globals").orElseThrow()).isInstanceOfSatisfying(
                    Outcome.GlobalsListed.class, listed -> assertThat(listed.rows()).hasSize(1));
            shell.ruleBase().session().setGlobal("auditLog", new java.util.ArrayList<>());
            shell.execute("/insert Person(name = \"Ann\")");
            Outcome fired = shell.execute("/fire").orElseThrow();
            assertThat(fired).isInstanceOfSatisfying(Outcome.RulesFired.class,
                    f -> assertThat(f.total()).isEqualTo(1));
        }

        @Test
        @DisplayName("a pending confirmation refuses another /drop, and any other command, "
                + "with the same message shape a pending snippet already gives")
        void pendingConfirmationRefusesOtherCommands() {
            shell.execute("declare Person\n    name : String\nend");
            shell.execute("/insert Person(name = \"Ann\")");
            shell.execute("/drop 1");

            Optional<Outcome> result = shell.execute("/insert Person(name = \"Bob\")");

            assertThat(result.orElseThrow()).isInstanceOfSatisfying(Outcome.NoOp.class,
                    noOp -> assertThat(noOp.explanation()).contains("confirmation is pending"));
            assertThat(shell.isPending()).isTrue();
        }
    }

    @Nested
    @DisplayName("/save end to end")
    class SaveDefinitions {

        @TempDir
        Path tempDir;

        @Test
        @DisplayName("/save writes a file that compiles as a "
                + "standalone DRL resource, and reports Saved with the right count")
        void saveWritesAFileThatCompilesStandaloneAndReportsSaved() throws Exception {
            shell.execute("declare Person\n    age : int\nend");
            shell.execute("rule \"adult\"\nwhen\n    Person(age >= 18)\nthen\nend");
            Path target = tempDir.resolve("out.drl");

            Optional<Outcome> result = shell.execute("/save " + target);

            assertThat(result.orElseThrow()).isInstanceOfSatisfying(Outcome.Saved.class, saved -> {
                assertThat(saved.path()).isEqualTo(target.toString());
                assertThat(saved.count()).isEqualTo(2);
            });
            assertThat(Files.readString(target)).contains("declare Person").contains("rule \"adult\"");
        }

        @Test
        @DisplayName("/save <path> <id> also writes every other active snippet that id's "
                + "own text mentions, even though only that id was named")
        void saveByIdAlsoWritesMentionedTypes() throws Exception {
            shell.execute("declare Person\n    age : int\nend");
            shell.execute("rule \"adult\"\nwhen\n    Person(age >= 18)\nthen\nend");
            Path target = tempDir.resolve("out.drl");

            Optional<Outcome> result = shell.execute("/save " + target + " 2");

            assertThat(result.orElseThrow()).isInstanceOfSatisfying(Outcome.Saved.class,
                    saved -> assertThat(saved.count()).isEqualTo(2));
            assertThat(Files.readString(target)).contains("declare Person").contains("rule \"adult\"");
        }

        @Test
        @DisplayName("/save <path> <id> writes a file a fresh Shell can "
                + "read back with /open - a dependency pulled in after the id named must not "
                + "be written after its own dependent")
        void saveByIdWritesAFileAFreshShellCanOpen() throws Exception {
            shell.execute("declare Parent\n    name : String\nend");
            shell.execute("declare Child extends Parent\n    age : int\nend");
            Path target = tempDir.resolve("out.drl");

            // "Child" is snippet 2; "Parent" (snippet 1) is pulled in only because Child's own
            // text mentions it - the exact shape that used to write Child before Parent.
            Optional<Outcome> saved = shell.execute("/save " + target + " 2");
            assertThat(saved.orElseThrow()).isInstanceOfSatisfying(Outcome.Saved.class,
                    outcome -> assertThat(outcome.count()).isEqualTo(2));

            try (Shell fresh = new Shell()) {
                Outcome loaded = fresh.execute("/open " + target).orElseThrow();
                assertThat(loaded).isInstanceOfSatisfying(Outcome.FileLoaded.class, fileLoaded -> {
                    assertThat(fileLoaded.failed()).as("failures: %s", fileLoaded.failures()).isZero();
                    // The two declarations, and the file's own "package rules;" line, which is
                    // installed as "import rules.*" - US-30's known limitation.
                    assertThat(fileLoaded.succeeded()).isEqualTo(3);
                });
                assertThat(fresh.ruleBase().factType("Child").orElse(null)).isNotNull();
            }
        }

        @Test
        @DisplayName("no fact, global value, or fact handle id ever reaches the written file")
        void workingMemoryNeverReachesTheWrittenFile() throws Exception {
            shell.execute("declare Person\n    name : String\nend");
            shell.execute("/insert Person(name = \"TopSecretValue\")");
            Path target = tempDir.resolve("out.drl");

            shell.execute("/save " + target);

            assertThat(Files.readString(target)).doesNotContain("TopSecretValue").doesNotContain("$1");
        }

        @Test
        @DisplayName("saving to an existing target asks for confirmation, and the original "
                + "file is untouched until answered")
        void saveToAnExistingTargetAsksForConfirmation() throws Exception {
            Path target = tempDir.resolve("out.drl");
            Files.writeString(target, "original content");
            shell.execute("declare Person\n    age : int\nend");

            Optional<Outcome> result = shell.execute("/save " + target);

            assertThat(result.orElseThrow()).isInstanceOfSatisfying(Outcome.OverwriteConfirmationRequired.class,
                    confirmation -> assertThat(confirmation.path()).isEqualTo(target.toString()));
            assertThat(Files.readString(target)).isEqualTo("original content");
        }

        @Test
        @DisplayName("answering yes overwrites it; no leaves the original file's bytes exactly as they were")
        void answeringYesOverwritesNoLeavesItUntouched() throws Exception {
            Path target = tempDir.resolve("out.drl");
            Files.writeString(target, "original content");
            shell.execute("declare Person\n    age : int\nend");
            shell.execute("/save " + target);

            Optional<Outcome> result = shell.execute("yes");

            assertThat(result.orElseThrow()).isInstanceOf(Outcome.Saved.class);
            assertThat(Files.readString(target)).contains("declare Person");

            Files.writeString(target, "original content");
            shell.execute("/save " + target);
            shell.execute("no");
            assertThat(Files.readString(target)).isEqualTo("original content");
        }

        @Test
        @DisplayName("--force on an existing target skips the confirmation and overwrites immediately")
        void forceSkipsConfirmationAndOverwritesImmediately() throws Exception {
            Path target = tempDir.resolve("out.drl");
            Files.writeString(target, "original content");
            shell.execute("declare Person\n    age : int\nend");

            Optional<Outcome> result = shell.execute("/save " + target + " --force");

            assertThat(result.orElseThrow()).isInstanceOf(Outcome.Saved.class);
            assertThat(Files.readString(target)).contains("declare Person");
        }

        @Test
        @DisplayName("--force written before the path, as Appendix A's own advertised "
                + "syntax allows for every other flag-bearing command, still saves - not "
                + "misread as the path itself with the real path read as a snippet id")
        void forceBeforeThePathStillSaves() throws Exception {
            Path target = tempDir.resolve("out.drl");
            shell.execute("declare Person\n    age : int\nend");

            Optional<Outcome> result = shell.execute("/save --force " + target);

            assertThat(result.orElseThrow()).isInstanceOf(Outcome.Saved.class);
            assertThat(Files.readString(target)).contains("declare Person");
        }

        @Test
        @DisplayName("saving to a path whose parent directory does not exist reports "
                + "SaveFailed and leaves no file at that path at all")
        void unwritableTargetReportsSaveFailedAndLeavesNoFile() {
            Path target = tempDir.resolve("no-such-dir").resolve("out.drl");
            shell.execute("declare Person\n    age : int\nend");

            Optional<Outcome> result = shell.execute("/save " + target);

            assertThat(result.orElseThrow()).isInstanceOf(Outcome.SaveFailed.class);
            assertThat(Files.exists(target)).isFalse();
        }

        @Test
        @DisplayName("/save to a filesystem root - a path with no parent - reports "
                + "SaveFailed rather than throwing a NullPointerException out of Shell.execute")
        void saveToAPathWithNoParentReportsSaveFailedRatherThanThrowing() {
            shell.execute("declare Person\n    age : int\nend");
            Path root = tempDir.getRoot();

            assertThatNoException().isThrownBy(() -> shell.execute("/save " + root + " --force"));

            Optional<Outcome> result = shell.execute("/save " + root + " --force");
            assertThat(result.orElseThrow()).isInstanceOf(Outcome.SaveFailed.class);
        }

        @Test
        @DisplayName("the same NullPointerException is reachable interactively too - "
                + "answering \"yes\" to overwrite a filesystem root reports SaveFailed")
        void answeringYesToOverwriteAFilesystemRootReportsSaveFailedRatherThanThrowing() {
            Path root = tempDir.getRoot();

            Optional<Outcome> asked = shell.execute("/save " + root);
            assertThat(asked.orElseThrow()).isInstanceOf(Outcome.OverwriteConfirmationRequired.class);

            assertThatNoException().isThrownBy(() -> shell.execute("yes"));
        }

        @Test
        @DisplayName("a path with an embedded NUL byte - unusable on any filesystem - "
                + "reports SaveFailed rather than an uncaught InvalidPathException, the same "
                + "guard /classpath add already has")
        void anUnparsablePathReportsSaveFailedRatherThanThrowing() {
            shell.execute("declare Person\n    age : int\nend");
            String unparsablePath = "bad" + (char) 0 + "path.drl";

            Optional<Outcome> result = shell.execute("/save " + unparsablePath);

            assertThat(result.orElseThrow()).isInstanceOf(Outcome.SaveFailed.class);
        }
    }

    @Nested
    @DisplayName("/open guards Path.of the same way /classpath add already does")
    class OpenInvalidPath {

        @Test
        @DisplayName("a path with an embedded NUL byte reports FileLoadRefused rather than an "
                + "uncaught InvalidPathException")
        void anUnparsablePathReportsFileLoadRefusedRatherThanThrowing() {
            String unparsablePath = "bad" + (char) 0 + "path.drl";

            assertThatNoException().isThrownBy(() -> shell.execute("/open " + unparsablePath));

            Optional<Outcome> result = shell.execute("/open " + unparsablePath);

            assertThat(result.orElseThrow()).isInstanceOf(Outcome.FileLoadRefused.class);
        }
    }

    @Nested
    @DisplayName("/insert end to end")
    class Insert {

        @Test
        @DisplayName("named fields insert a Person as $1; a "
                + "second insert of the same shape gets $2")
        void namedFieldInsertReturnsIncrementingHandles() {
            declarePerson();

            Outcome first = shell.execute("/insert Person(name = \"Ann\", age = 30)").orElseThrow();
            Outcome second = shell.execute("/insert Person(name = \"Bob\", age = 12)").orElseThrow();

            assertThat(first).isInstanceOfSatisfying(Outcome.Inserted.class, inserted -> {
                assertThat(inserted.handleId()).isEqualTo(1);
                assertThat(inserted.typeName()).isEqualTo("Person");
                assertThat(inserted.fields()).containsExactly(
                        new Outcome.FieldValue("name", "\"Ann\""),
                        new Outcome.FieldValue("age", "30"));
            });
            assertThat(second).isInstanceOfSatisfying(Outcome.Inserted.class,
                    inserted -> assertThat(inserted.handleId()).isEqualTo(2));
            assertThat(shell.ruleBase().session().getFactCount()).isEqualTo(2);
        }

        @Test
        @DisplayName("a Java expression inserts exactly as a named-field list does")
        void javaExpressionInsertWorksTooAndReportsTheSameShapeOfOutcome() {
            declarePerson();

            Outcome result = shell.execute("/insert new Person(\"Ann\", 30)").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.Inserted.class, inserted -> {
                assertThat(inserted.handleId()).isEqualTo(1);
                assertThat(inserted.typeName()).isEqualTo("Person");
            });
        }

        @Test
        @DisplayName("a Java expression yielding an object with no matching declared type "
                + "still inserts, reporting an empty field list rather than throwing")
        void aJavaExpressionYieldingANonDeclaredTypeStillInserts() {
            Outcome result = shell.execute("/insert java.util.List.of(\"A1\", \"A2\")").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.Inserted.class, inserted -> {
                assertThat(inserted.handleId()).isEqualTo(1);
                assertThat(inserted.fields()).isEmpty();
            });
        }

        @Test
        @DisplayName("a bare, non-'new' constructor-shaped value is rejected end to end, "
                + "through Shell.execute")
        void bareConstructorShapeIsRejectedThroughShell() {
            declarePerson();

            Outcome result = shell.execute("/insert Person(\"Ann\", 30)").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.Rejected.class,
                    rejected -> assertThat(rejected.diagnostics()).singleElement()
                            .satisfies(d -> assertThat(d.message()).contains("new Person(\"Ann\", 30)")));
        }

        @Test
        @DisplayName("no rules fire on insert - fireAllRules is never called - firing is /fire's job")
        void noRulesFireOnInsert() {
            declarePerson();
            shell.execute("""
                    rule "adult"
                    when
                        $p : Person(age >= 18)
                    then
                        modify($p) { setAge(999) }
                    end
                    """);

            shell.execute("/insert Person(name = \"Ann\", age = 30)");

            assertThat(shell.ruleBase().factType("Person").orElse(null)).isNotNull();
            Object onlyFact = shell.ruleBase().session().getObjects().iterator().next();
            assertThat(shell.ruleBase().factType("Person").orElse(null).get(onlyFact, "age"))
                    .as("the rule would have fired if /insert had called fireAllRules")
                    .isEqualTo(30);
        }

        @Test
        @DisplayName("/insert several facts at once via ';' inserts and reports both")
        void multiInsertViaSemicolonInsertsAndReportsBoth() {
            declarePerson();

            Outcome result = shell.execute(
                    "/insert Person(name = \"Ann\", age = 30); Person(name = \"Bob\", age = 12)").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.InsertedMany.class, many -> {
                assertThat(many.inserted()).extracting(Outcome.Inserted::handleId).containsExactly(1, 2);
                assertThat(many.inserted()).extracting(i -> i.fields().get(0).value())
                        .containsExactly("\"Ann\"", "\"Bob\"");
            });
            assertThat(shell.ruleBase().session().getFactCount()).isEqualTo(2);
        }

        @Nested
        @DisplayName("a rejected insert leaves the session exactly as it was")
        class Pristine {

            @Test
            @DisplayName("an unknown type is rejected, naming it, and consumes no fact handle id")
            void unknownTypeConsumesNoHandleId() {
                Outcome rejection = shell.execute("/insert Ghost(x = 1)").orElseThrow();
                assertThat(rejection).isInstanceOfSatisfying(Outcome.Rejected.class,
                        rejected -> assertThat(rejected.diagnostics()).singleElement()
                                .satisfies(d -> assertThat(d.message()).contains("Ghost")));

                declarePerson();
                Outcome firstRealInsert = shell.execute("/insert Person(name = \"Ann\", age = 30)").orElseThrow();
                assertThat(firstRealInsert).isInstanceOfSatisfying(Outcome.Inserted.class,
                        inserted -> assertThat(inserted.handleId())
                                .as("the rejected Ghost insert must not have consumed $1")
                                .isEqualTo(1));
            }

            @Test
            @DisplayName("an unknown field is rejected, naming it and the type, and nothing is inserted")
            void unknownFieldRejectsAndInsertsNothing() {
                declarePerson();

                Outcome rejection = shell.execute("/insert Person(nickname = \"Ann\")").orElseThrow();

                assertThat(rejection).isInstanceOfSatisfying(Outcome.Rejected.class,
                        rejected -> assertThat(rejected.diagnostics()).singleElement()
                                .satisfies(d -> assertThat(d.message()).contains("Person").contains("nickname")));
                assertThat(shell.ruleBase().session().getFactCount()).isZero();
            }

            @Test
            @DisplayName("a value that fails to evaluate is rejected, naming the field, and "
                    + "nothing is inserted")
            void failingValueRejectsAndInsertsNothing() {
                declarePerson();

                Outcome rejection = shell.execute("/insert Person(age = (((not valid)))").orElseThrow();

                assertThat(rejection).isInstanceOf(Outcome.Rejected.class);
                assertThat(shell.ruleBase().session().getFactCount()).isZero();
            }

            @Test
            @DisplayName("a value of the wrong type is rejected naming the field, not thrown, "
                    + "and consumes no fact handle id")
            void wrongTypedValueRejectsAndConsumesNoHandleId() {
                declarePerson();

                Outcome rejection = shell.execute("/insert Person(name = \"Ann\", age = \"thirty\")").orElseThrow();

                assertThat(rejection).isInstanceOfSatisfying(Outcome.Rejected.class,
                        rejected -> assertThat(rejected.diagnostics()).singleElement()
                                .satisfies(d -> assertThat(d.message()).contains("age")));
                assertThat(shell.ruleBase().session().getFactCount()).isZero();

                Outcome firstRealInsert = shell.execute("/insert Person(name = \"Ann\", age = 30)").orElseThrow();
                assertThat(firstRealInsert).isInstanceOfSatisfying(Outcome.Inserted.class,
                        inserted -> assertThat(inserted.handleId())
                                .as("the rejected wrong-typed insert must not have consumed $1")
                                .isEqualTo(1));
            }

            @Test
            @DisplayName("an expression evaluating to null is rejected rather than inserted, "
                    + "consumes no handle id, and never poisons a later /facts (found running "
                    + "the shell: a null fact permanently breaks /facts once registered)")
            void nullExpressionRejectsConsumesNoHandleIdAndNeverPoisonsFacts() {
                Outcome rejection = shell.execute("/insert null").orElseThrow();

                assertThat(rejection).isInstanceOf(Outcome.Rejected.class);
                assertThat(shell.ruleBase().session().getFactCount()).isZero();

                declarePerson();
                Outcome firstRealInsert = shell.execute("/insert Person(name = \"Ann\", age = 30)").orElseThrow();
                assertThat(firstRealInsert).isInstanceOfSatisfying(Outcome.Inserted.class,
                        inserted -> assertThat(inserted.handleId())
                                .as("the rejected null insert must not have consumed $1")
                                .isEqualTo(1));

                Outcome factsAfter = shell.execute("/facts").orElseThrow();
                assertThat(factsAfter).isInstanceOfSatisfying(Outcome.FactsListed.class,
                        listed -> assertThat(listed.rows()).hasSize(1));
            }

            @Test
            @DisplayName("in a multi-insert, one bad value rejects the whole command and "
                    + "inserts nothing, not even the good ones before it")
            void oneBadValueInAMultiInsertRejectsAllOfThem() {
                declarePerson();

                Outcome rejection = shell.execute(
                        "/insert Person(name = \"Ann\", age = 30); Ghost(x = 1)").orElseThrow();

                assertThat(rejection).isInstanceOf(Outcome.Rejected.class);
                assertThat(shell.ruleBase().session().getFactCount())
                        .as("the valid Person before the bad Ghost must not have been inserted either")
                        .isZero();

                Outcome firstRealInsert = shell.execute("/insert Person(name = \"Ann\", age = 30)").orElseThrow();
                assertThat(firstRealInsert).isInstanceOfSatisfying(Outcome.Inserted.class,
                        inserted -> assertThat(inserted.handleId())
                                .as("the rejected multi-insert must not have consumed $1")
                                .isEqualTo(1));
            }
        }

        private void declarePerson() {
            shell.execute("""
                    declare Person
                        name : String
                        age  : int
                    end
                    """);
        }
    }

    @Nested
    @DisplayName("/update end to end")
    class Update {

        @Test
        @DisplayName("replaces the object behind the handle, "
                + "keeps the same id, and notifies the engine")
        void updateReplacesTheObjectBehindTheHandle() {
            declarePerson();
            shell.execute("/insert Person(name = \"Ann\", age = 30)");
            FactHandle before = shell.ruleBase().session().getFactHandles().iterator().next();

            Outcome outcome = shell.execute("/update $1 Person(name = \"Ann\", age = 31)").orElseThrow();

            assertThat(outcome).isInstanceOfSatisfying(Outcome.FactReplaced.class, replaced -> {
                assertThat(replaced.handleId()).isEqualTo(1);
                assertThat(replaced.typeName()).isEqualTo("Person");
                assertThat(replaced.fields()).containsExactly(
                        new Outcome.FieldValue("name", "\"Ann\""),
                        new Outcome.FieldValue("age", "31"));
            });
            assertThat(shell.ruleBase().session().getFactCount()).isEqualTo(1);
            FactHandle after = shell.ruleBase().session().getFactHandles().iterator().next();
            assertThat(after)
                    .as("session.update preserves handle identity")
                    .isEqualTo(before);
        }

        @Test
        @DisplayName("updating an immutable fact (a record) succeeds exactly as the mutable "
                + "case does - the story's own scenario")
        void updatingAnImmutableFactSucceeds() {
            shell.execute("/insert new dev.kierat.drlshell.fixtures.PersonRecord(\"Ann\", 30)");

            Outcome outcome = shell.execute(
                    "/update $1 new dev.kierat.drlshell.fixtures.PersonRecord(\"Ann\", 31)")
                    .orElseThrow();

            assertThat(outcome).isInstanceOf(Outcome.FactReplaced.class);
            Object updated = shell.ruleBase().session().getObjects().iterator().next();
            assertThat(updated.toString()).contains("31");
        }

        @Test
        @DisplayName("a field left unrestated is visible as null in the echo - nothing is "
                + "silently carried over from the previous value")
        void aFieldLeftUnrestatedIsVisibleAsNullInTheEcho() {
            declarePerson();
            shell.execute("/insert Person(name = \"Ann\", age = 30)");

            Outcome outcome = shell.execute("/update $1 Person(age = 31)").orElseThrow();

            assertThat(outcome).isInstanceOfSatisfying(Outcome.FactReplaced.class,
                    replaced -> assertThat(replaced.fields()).containsExactly(
                            new Outcome.FieldValue("name", "null"),
                            new Outcome.FieldValue("age", "31")));
        }

        @Test
        @DisplayName("an update equal to the current value is a no-op, and session.update is "
                + "never called - the object behind the handle is untouched, same identity")
        void anUpdateEqualToTheCurrentValueIsANoOp() {
            declarePerson();
            shell.execute("/insert Person(name = \"Ann\", age = 30)");
            Object original = shell.ruleBase().session().getObjects().iterator().next();

            Outcome outcome = shell.execute("/update $1 Person(name = \"Ann\", age = 30)").orElseThrow();

            assertThat(outcome).isInstanceOfSatisfying(Outcome.NoOp.class,
                    noOp -> assertThat(noOp.explanation()).contains("$1"));
            Object stillThere = shell.ruleBase().session().getObjects().iterator().next();
            assertThat(stillThere)
                    .as("session.update must never have been called for a no-op")
                    .isSameAs(original);
        }

        @Nested
        @DisplayName("a rejected /update leaves the session exactly as it was")
        class Pristine {

            @Test
            @DisplayName("a type-changing update is rejected, naming both types and stating the story's own exact wording "
                    + "- 'may not change a fact's type', suggesting /delete then /insert - two separate scenario lines, "
                    + "both load-bearing - and changes nothing")
            void aTypeChangingUpdateIsRejected() {
                declarePerson();
                shell.execute("declare Order\n    total : double\nend");
                shell.execute("/insert Person(name = \"Ann\", age = 30)");

                Outcome rejection = shell.execute("/update $1 Order(total = 9.99)").orElseThrow();

                assertThat(rejection).isInstanceOfSatisfying(Outcome.Rejected.class,
                        rejected -> assertThat(rejected.diagnostics()).singleElement().satisfies(d -> {
                            assertThat(d.message()).contains("Person").contains("Order");
                            assertThat(d.message())
                                    .as("'an error states that an update may not change a fact's type'")
                                    .contains("may not change a fact's type");
                            assertThat(d.message())
                                    .as("'and suggests /delete followed by /insert'")
                                    .contains("/delete").contains("/insert");
                        }));
                assertThat(shell.execute("/facts $1").orElseThrow()).isInstanceOfSatisfying(
                        Outcome.FactInspected.class, inspected -> assertThat(inspected.typeName()).isEqualTo("Person"));
            }

            @Test
            @DisplayName("an unknown handle is rejected naming it, with the story's own exact "
                    + "wording - 'unknown or has been retracted' - and changes nothing")
            void anUnknownHandleIsRejected() {
                declarePerson();

                Outcome rejection = shell.execute("/update $99 Person(name = \"Ann\", age = 30)").orElseThrow();

                assertThat(rejection).isInstanceOfSatisfying(Outcome.Rejected.class,
                        rejected -> assertThat(rejected.diagnostics()).singleElement().satisfies(d -> {
                            assertThat(d.message()).contains("$99");
                            assertThat(d.message())
                                    .as("'the handle is unknown or has been retracted'")
                                    .contains("unknown or has been retracted");
                        }));
                assertThat(shell.ruleBase().session().getFactCount()).isZero();
            }

            @Test
            @DisplayName("a value that cannot be constructed is rejected, and the existing "
                    + "fact is left untouched")
            void aValueThatCannotBeConstructedIsRejected() {
                declarePerson();
                shell.execute("/insert Person(name = \"Ann\", age = 30)");

                Outcome rejection = shell.execute("/update $1 Person(nickname = \"Ann\")").orElseThrow();

                assertThat(rejection).isInstanceOf(Outcome.Rejected.class);
                Object stillThere = shell.ruleBase().session().getObjects().iterator().next();
                assertThat(stillThere.toString()).contains("30");
            }
        }

        @Test
        @DisplayName("/update with fewer than two tokens is a located NoOp, never an exception")
        void fewerThanTwoTokensIsANoOp() {
            assertThat(shell.execute("/update $1").orElseThrow()).isInstanceOf(Outcome.NoOp.class);
            assertThat(shell.execute("/update").orElseThrow()).isInstanceOf(Outcome.NoOp.class);
        }

        @Test
        @DisplayName("/update <pattern> <value> with exactly one match updates it, "
                + "the story's own worked example")
        void updateByPatternWithOneMatchUpdatesIt() {
            declarePerson();
            shell.execute("/insert Person(name = \"Ann\", age = 30)");

            Outcome outcome = shell.execute(
                    "/update Person(name == \"Ann\") Person(name = \"Ann\", age = 31)").orElseThrow();

            assertThat(outcome).isInstanceOfSatisfying(Outcome.FactReplaced.class, replaced -> {
                assertThat(replaced.handleId()).isEqualTo(1);
                assertThat(replaced.fields()).contains(new Outcome.FieldValue("age", "31"));
            });
        }

        @Test
        @DisplayName("/update <pattern> <value> matching nothing is a NoOp")
        void updateByPatternMatchingNothingIsANoOp() {
            declarePerson();

            Outcome outcome = shell.execute(
                    "/update Person(age > 999) Person(name = \"Ann\", age = 31)").orElseThrow();

            assertThat(outcome).isInstanceOf(Outcome.NoOp.class);
        }

        @Test
        @DisplayName("/update <pattern> <value> matching several facts without --all "
                + "refuses the whole command and changes nothing, the same as /delete")
        void updateByAmbiguousPatternRefusesAndChangesNothing() {
            declarePerson();
            shell.execute("/insert Person(name = \"Ann\", age = 12)");
            shell.execute("/insert Person(name = \"Bob\", age = 15)");

            Outcome outcome = shell.execute(
                    "/update Person(age < 18) Person(name = \"?\", age = 0)").orElseThrow();

            assertThat(outcome).isInstanceOfSatisfying(Outcome.Rejected.class,
                    rejected -> assertThat(rejected.diagnostics()).singleElement()
                            .satisfies(d -> assertThat(d.message()).contains("--all")));
            assertThat(shell.execute("/facts $1").orElseThrow()).isInstanceOfSatisfying(
                    Outcome.FactInspected.class, inspected -> assertThat(inspected.fields())
                            .anySatisfy(f -> assertThat(f.value()).isEqualTo("\"Ann\"")));
        }

        @Test
        @DisplayName("/update --all <pattern> <value> updates every match, unconditionally")
        void updateAllByPatternUpdatesEveryMatch() {
            declarePerson();
            shell.execute("/insert Person(name = \"Ann\", age = 12)");
            shell.execute("/insert Person(name = \"Bob\", age = 15)");
            shell.execute("/insert Person(name = \"Cid\", age = 20)");

            Outcome outcome = shell.execute(
                    "/update --all Person(age < 18) Person(name = \"?\", age = 0)").orElseThrow();

            assertThat(outcome).isInstanceOfSatisfying(Outcome.FactReplacedMany.class,
                    many -> assertThat(many.replaced()).hasSize(2)
                            .allSatisfy(r -> assertThat(r.fields())
                                    .contains(new Outcome.FieldValue("age", "0"))));
        }

        @Test
        @DisplayName("a type-changing bulk update is Rejected, naming both types, "
                + "exactly as the single-fact case already refuses one")
        void updateAllByPatternWithATypeChangeIsRejected() {
            declarePerson();
            shell.execute("declare Order\n    total : double\nend");
            shell.execute("/insert Person(name = \"Ann\", age = 12)");
            shell.execute("/insert Person(name = \"Bob\", age = 15)");

            Outcome outcome = shell.execute("/update --all Person(age < 18) Order(total = 1.0)").orElseThrow();

            assertThat(outcome).isInstanceOfSatisfying(Outcome.Rejected.class,
                    rejected -> assertThat(rejected.diagnostics()).singleElement()
                            .satisfies(d -> assertThat(d.message()).contains("Person").contains("Order")));
        }

        @Test
        @DisplayName("a type-changing bulk update is Rejected even when only "
                + "a LATER match, not the first, is the one whose type would actually change - "
                + "the type guard's own class Javadoc calls this check mandatory, and the "
                + "single-fact ($N) path already refuses it; only --all's own guard, checked "
                + "once against entries.get(0), missed a pattern (Object()) that matches facts "
                + "of more than one runtime type")
        void updateAllRefusesATypeChangeEvenWhenOnlyALaterMatchWouldChangeType() {
            declarePerson();
            shell.execute("/insert Person(name = \"Ann\", age = 30)");
            shell.execute("/insert new java.util.ArrayList()");

            Outcome outcome = shell.execute("/update --all Object() Person(name = \"Zed\")").orElseThrow();

            assertThat(outcome).isInstanceOfSatisfying(Outcome.Rejected.class,
                    rejected -> assertThat(rejected.diagnostics()).singleElement()
                            .satisfies(d -> assertThat(d.message())
                                    .contains("ArrayList").contains("Person")));
            // Nothing changed - not even the entry whose type genuinely matched (the all-or-nothing
            // discipline, the same this command already applies to a single rejected value in a
            // multi-fact /insert).
            assertThat(shell.execute("/facts $1").orElseThrow()).isInstanceOfSatisfying(
                    Outcome.FactInspected.class, inspected -> assertThat(inspected.fields())
                            .contains(new Outcome.FactField("name", "String", "\"Ann\"")));
        }

        private void declarePerson() {
            shell.execute("""
                    declare Person
                        name : String
                        age  : int
                    end
                    """);
        }
    }

    @Nested
    @DisplayName("/delete end to end")
    class Delete {

        @Test
        @DisplayName("/delete $1 retracts the fact, working "
                + "memory drops to zero, and a following /facts reports \"no facts\"")
        void deleteByIdRetractsTheFact() {
            declarePerson();
            shell.execute("/insert Person(name = \"Ann\", age = 30)");

            Outcome outcome = shell.execute("/delete $1").orElseThrow();

            assertThat(outcome).isInstanceOfSatisfying(Outcome.Retracted.class, retracted -> {
                assertThat(retracted.handleId()).isEqualTo(1);
                assertThat(retracted.typeName()).isEqualTo("Person");
                assertThat(retracted.fields()).containsExactly(
                        new Outcome.FieldValue("name", "\"Ann\""),
                        new Outcome.FieldValue("age", "30"));
            });
            assertThat(shell.ruleBase().session().getFactCount()).isZero();
            assertThat(shell.execute("/facts").orElseThrow()).isInstanceOfSatisfying(
                    Outcome.FactsListed.class, listed -> assertThat(listed.rows()).isEmpty());
        }

        @Test
        @DisplayName("/delete $1 $3 retracts both, in the order given, and leaves the fact "
                + "named by neither id untouched")
        void deleteSeveralHandlesRetractsBothInOrder() {
            declarePerson();
            shell.execute("/insert Person(name = \"Ann\", age = 30)");
            shell.execute("/insert Person(name = \"Bob\", age = 12)");
            shell.execute("/insert Person(name = \"Cid\", age = 40)");

            Outcome outcome = shell.execute("/delete $1 $3").orElseThrow();

            assertThat(outcome).isInstanceOfSatisfying(Outcome.RetractedMany.class,
                    many -> assertThat(many.retracted()).extracting(Outcome.Retracted::handleId)
                            .containsExactly(1, 3));
            assertThat(shell.ruleBase().session().getFactCount()).isEqualTo(1);
            assertThat(shell.execute("/facts $2").orElseThrow()).isInstanceOf(Outcome.FactInspected.class);
        }

        @Test
        @DisplayName("/delete --all on an empty working memory reports zero, not an error")
        void deleteAllOnEmptyWorkingMemoryReportsZero() {
            Outcome outcome = shell.execute("/delete --all").orElseThrow();

            assertThat(outcome).isEqualTo(new Outcome.AllRetracted(0));
        }

        @Test
        @DisplayName("/delete --all empties working memory, reports the count, and leaves "
                + "every definition in force - a following /insert and /fire still work")
        void deleteAllPreservesDefinitions() {
            declarePersonAndAdultRule();
            shell.execute("/insert Person(name = \"Ann\", age = 30)");
            shell.execute("/insert Person(name = \"Bob\", age = 12)");

            Outcome outcome = shell.execute("/delete --all").orElseThrow();

            assertThat(outcome).isEqualTo(new Outcome.AllRetracted(2));
            assertThat(shell.ruleBase().session().getFactCount()).isZero();

            shell.execute("/insert Person(name = \"Cid\", age = 40)");
            Outcome fired = shell.execute("/fire").orElseThrow();
            assertThat(fired).isInstanceOfSatisfying(Outcome.RulesFired.class,
                    rulesFired -> assertThat(rulesFired.total()).isEqualTo(1));
        }

        @Nested
        @DisplayName("a rejected /delete leaves the session exactly as it was")
        class Pristine {

            @Test
            @DisplayName("an id never assigned is rejected naming the handle, and changes nothing")
            void anUnassignedIdIsRejectedAndChangesNothing() {
                declarePerson();
                shell.execute("/insert Person(name = \"Ann\", age = 30)");

                Outcome rejection = shell.execute("/delete $99").orElseThrow();

                assertThat(rejection).isInstanceOfSatisfying(Outcome.Rejected.class,
                        rejected -> assertThat(rejected.diagnostics()).singleElement()
                                .satisfies(d -> assertThat(d.message()).contains("$99")));
                assertThat(shell.ruleBase().session().getFactCount()).isEqualTo(1);
            }

            @Test
            @DisplayName("an already-deleted id is rejected the same way a never-assigned one is")
            void anAlreadyDeletedIdIsRejected() {
                declarePerson();
                shell.execute("/insert Person(name = \"Ann\", age = 30)");
                shell.execute("/delete $1");

                Outcome rejection = shell.execute("/delete $1").orElseThrow();

                assertThat(rejection).isInstanceOfSatisfying(Outcome.Rejected.class,
                        rejected -> assertThat(rejected.diagnostics()).singleElement()
                                .satisfies(d -> assertThat(d.message()).contains("$1")));
            }

            @Test
            @DisplayName("in a multi-id delete, one bad id rejects the whole command and "
                    + "retracts neither, not even the good one before it")
            void oneBadIdInAMultiDeleteRejectsAllOfThem() {
                declarePerson();
                shell.execute("/insert Person(name = \"Ann\", age = 30)");

                Outcome rejection = shell.execute("/delete $1 $99").orElseThrow();

                assertThat(rejection).isInstanceOf(Outcome.Rejected.class);
                assertThat(shell.ruleBase().session().getFactCount())
                        .as("the valid $1 alongside the bad $99 must not have been retracted")
                        .isEqualTo(1);
                assertThat(shell.execute("/facts $1").orElseThrow()).isInstanceOf(Outcome.FactInspected.class);
            }
        }

        @Test
        @DisplayName("/delete with no argument is a located NoOp, never an exception")
        void noArgumentIsANoOp() {
            assertThat(shell.execute("/delete ").orElseThrow()).isInstanceOf(Outcome.NoOp.class);
        }

        @Test
        @DisplayName("/delete <pattern> with exactly one match retracts it, exactly "
                + "as /delete $N would")
        void deleteByPatternWithOneMatchRetractsIt() {
            declarePerson();
            shell.execute("/insert Person(name = \"Ann\", age = 30)");

            Outcome outcome = shell.execute("/delete Person(name == \"Ann\")").orElseThrow();

            assertThat(outcome).isInstanceOfSatisfying(Outcome.Retracted.class,
                    retracted -> assertThat(retracted.handleId()).isEqualTo(1));
            assertThat(shell.ruleBase().session().getFactCount()).isZero();
        }

        @Test
        @DisplayName("/delete <pattern> matching nothing is a NoOp, a warning not an "
                + "error, per the story's own wording")
        void deleteByPatternMatchingNothingIsANoOp() {
            declarePerson();

            Outcome outcome = shell.execute("/delete Person(age > 999)").orElseThrow();

            assertThat(outcome).isInstanceOf(Outcome.NoOp.class);
        }

        @Test
        @DisplayName("/delete <pattern> matching several facts without --all refuses "
                + "the whole command, lists the matching ids, and changes nothing")
        void deleteByAmbiguousPatternRefusesAndListsIds() {
            declarePerson();
            shell.execute("/insert Person(name = \"Ann\", age = 12)");
            shell.execute("/insert Person(name = \"Bob\", age = 15)");
            shell.execute("/insert Person(name = \"Cid\", age = 20)");

            Outcome outcome = shell.execute("/delete Person(age < 18)").orElseThrow();

            assertThat(outcome).isInstanceOfSatisfying(Outcome.Rejected.class, rejected -> {
                assertThat(rejected.diagnostics()).singleElement().satisfies(d -> {
                    assertThat(d.message()).contains("$1").contains("$2").contains("--all");
                });
            });
            assertThat(shell.ruleBase().session().getFactCount())
                    .as("an ambiguous pattern must change nothing")
                    .isEqualTo(3);
        }

        @Test
        @DisplayName("/delete --all <pattern> retracts every match and reports the count")
        void deleteAllByPatternRetractsEveryMatch() {
            declarePerson();
            shell.execute("/insert Person(name = \"Ann\", age = 12)");
            shell.execute("/insert Person(name = \"Bob\", age = 15)");
            shell.execute("/insert Person(name = \"Cid\", age = 20)");

            Outcome outcome = shell.execute("/delete --all Person(age < 18)").orElseThrow();

            assertThat(outcome)
                    .as("workingMemoryFullyCleared is false - this is a "
                            + "scoped retraction, not a claim that working memory is empty")
                    .isEqualTo(new Outcome.AllRetracted(2, false));
            assertThat(shell.ruleBase().session().getFactCount())
                    .as("only the two matches are gone; Cid (age 20) survives")
                    .isEqualTo(1);
        }

        @Test
        @DisplayName("an unresolvable type inside a pattern is Rejected by the real "
                + "compiler, not silently swallowed")
        void deleteByPatternWithUnresolvableTypeIsRejected() {
            Outcome outcome = shell.execute("/delete Ghost(x == 1)").orElseThrow();

            assertThat(outcome).isInstanceOf(Outcome.Rejected.class);
        }

        private void declarePerson() {
            shell.execute("""
                    declare Person
                        name : String
                        age  : int
                    end
                    """);
        }

        private void declarePersonAndAdultRule() {
            declarePerson();
            shell.execute("""
                    rule "adult"
                    when
                        $p : Person(age >= 18)
                    then
                        // no-op consequence: only the firing count matters here
                    end
                    """);
        }
    }

    @Nested
    @DisplayName("/facts end to end")
    class Facts {

        @Test
        @DisplayName("/facts with no argument lists every live "
                + "fact, in insertion order")
        void listsAllFactsInInsertionOrder() {
            declarePerson();
            shell.execute("/insert Person(name = \"Ann\", age = 30)");
            shell.execute("/insert Person(name = \"Bob\", age = 12)");

            Outcome result = shell.execute("/facts").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.FactsListed.class, listed -> {
                assertThat(listed.rows()).extracting(Outcome.FactRow::handleId).containsExactly(1, 2);
                assertThat(listed.rows()).extracting(Outcome.FactRow::typeName).containsOnly("Person");
                assertThat(listed.rows().get(0).fields()).containsExactly(
                        new Outcome.FieldValue("name", "\"Ann\""),
                        new Outcome.FieldValue("age", "30"));
            });
        }

        @Test
        @DisplayName("an empty working memory lists zero rows")
        void emptyWorkingMemoryListsZeroRows() {
            Outcome result = shell.execute("/facts").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.FactsListed.class,
                    listed -> assertThat(listed.rows()).isEmpty());
        }

        @Test
        @DisplayName("filtering by type returns only facts of that type")
        void filterByTypeReturnsOnlyThatType() {
            declarePerson();
            shell.execute("""
                    declare Order
                        buyer : String
                    end
                    """);
            shell.execute("/insert Person(name = \"Ann\", age = 30)");
            shell.execute("/insert Order(buyer = \"Ann\")");

            Outcome result = shell.execute("/facts Person").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.FactsListed.class,
                    listed -> assertThat(listed.rows()).extracting(Outcome.FactRow::typeName)
                            .containsExactly("Person"));
        }

        @Test
        @DisplayName("filtering by a non-declared runtime type (a plain "
                + "Java expression's own value, not a declared type FactType could ever "
                + "resolve) lists it - the same type name /facts's own listing just printed")
        void filterByANonDeclaredRuntimeTypeListsIt() {
            declarePerson();
            shell.execute("/insert Person(name = \"Ann\", age = 30)");
            shell.execute("/insert new java.util.ArrayList()");

            Outcome result = shell.execute("/facts ArrayList").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.FactsListed.class,
                    listed -> assertThat(listed.rows()).extracting(Outcome.FactRow::typeName)
                            .containsExactly("ArrayList"));
        }

        @Test
        @DisplayName("filtering by an unknown type names the type, rather than an empty result")
        void filterByUnknownTypeNamesIt() {
            Outcome result = shell.execute("/facts Ghost").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.NoOp.class,
                    noOp -> assertThat(noOp.explanation()).contains("Ghost"));
        }

        @Test
        @DisplayName("inspecting one fact in full shows every field with its declared type")
        void inspectOneFactInFull() {
            declarePerson();
            shell.execute("/insert Person(name = \"Ann\", age = 30)");

            Outcome result = shell.execute("/facts $1").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.FactInspected.class, inspected -> {
                assertThat(inspected.handleId()).isEqualTo(1);
                assertThat(inspected.typeName()).isEqualTo("Person");
                assertThat(inspected.fields()).containsExactly(
                        new Outcome.FactField("name", "String", "\"Ann\""),
                        new Outcome.FactField("age", "int", "30"));
            });
        }

        @Test
        @DisplayName("inspecting an id that was never assigned reports it, rather than throwing")
        void inspectingAnUnknownIdReportsIt() {
            Outcome result = shell.execute("/facts $99").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.NoOp.class,
                    noOp -> assertThat(noOp.explanation()).contains("$99"));
        }

        @Test
        @DisplayName("filtering by a "
                + "pattern lists exactly the matching facts, not a 'not supported yet' NoOp")
        void patternFilterListsMatchingFacts() {
            declarePerson();
            shell.execute("/insert Person(name = \"Ann\", age = 12)");
            shell.execute("/insert Person(name = \"Bob\", age = 30)");

            Outcome result = shell.execute("/facts Person(age < 18)").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.FactsListed.class,
                    listed -> assertThat(listed.rows()).extracting(Outcome.FactRow::handleId)
                            .containsExactly(1));
        }

        @Test
        @DisplayName("a pattern matching nothing lists zero rows, not an error")
        void patternFilterWithNoMatchesListsZeroRows() {
            declarePerson();

            Outcome result = shell.execute("/facts Person(age > 999)").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.FactsListed.class,
                    listed -> assertThat(listed.rows()).isEmpty());
        }

        @Test
        @DisplayName("/facts's own constraint-slot guard refuses an assignment "
                + "in a pattern, naming /facts's argument, before it ever reaches the compiler")
        void patternFilterRefusesAnAssignment() {
            declarePerson();

            Outcome result = shell.execute("/facts Person(name = \"Ann\")").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.Rejected.class, rejected -> {
                String message = rejected.diagnostics().getFirst().message();
                assertThat(message).contains("/facts's argument");
                assertThat(message).contains("==");
                assertThat(message).doesNotContainIgnoringCase("query");
            });
        }

        @Test
        @DisplayName("no /facts variant changes working memory or the rule base")
        void factsNeverMutatesTheSession() {
            declarePerson();
            shell.execute("/insert Person(name = \"Ann\", age = 30)");
            long before = shell.ruleBase().session().getFactCount();

            shell.execute("/facts");
            shell.execute("/facts Person");
            shell.execute("/facts $1");
            shell.execute("/facts Ghost");
            shell.execute("/facts $99");

            assertThat(shell.ruleBase().session().getFactCount()).isEqualTo(before);
        }

        @Test
        @DisplayName("the gap the test above once documented is closed: a declare redefinition now retracts facts of that "
                + "type before the rebuild, so /facts and getFactCount() agree - no stale generation is ever reachable "
                + "through the real command surface any more (ShellTest.RedefineFactType carries the full regression "
                + "coverage for this)")
        void redeclaringNoLongerLeavesAStaleGenerationBehind() {
            declarePerson();
            shell.execute("/insert Person(name = \"Ann\", age = 30)");

            shell.execute("""
                    declare Person
                        name  : String
                        age   : int
                        email : String
                    end
                    """);

            assertThat(shell.ruleBase().session().getFactCount()).isZero();

            Outcome result = shell.execute("/facts").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.FactsListed.class,
                    listed -> assertThat(listed.rows()).isEmpty());
        }

        @Test
        @DisplayName("a fact a rule's own consequence inserts logically is "
                + "listed too, not only facts the shell itself inserted - reproduces the bug "
                + "reported live: getObjects() counts it, /facts used to silently omit it "
                + "because FactHandleRegistry never saw a handle it did not create itself")
        void aLogicallyInsertedFactIsListedToo() {
            declarePerson();
            shell.execute("""
                    declare Adult
                    end
                    """);
            shell.execute("/insert Person(name = \"Ann\", age = 30)");
            shell.execute("""
                    rule "adult"
                    when
                        $p : Person(age >= 18)
                    then
                        insertLogical(new Adult());
                    end
                    """);

            shell.ruleBase().session().fireAllRules();

            Outcome result = shell.execute("/facts").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.FactsListed.class,
                    listed -> assertThat(listed.rows()).extracting(Outcome.FactRow::typeName)
                            .containsExactlyInAnyOrder("Person", "Adult"));
        }

        @Test
        @DisplayName("a logically-inserted fact's assigned id is stable across repeated "
                + "/facts calls, the same monotonic-and-never-reused discipline explicit "
                + "/insert ids already carry")
        void aLogicallyInsertedFactKeepsTheSameIdAcrossRepeatedCalls() {
            declarePerson();
            shell.execute("""
                    declare Adult
                    end
                    """);
            shell.execute("/insert Person(name = \"Ann\", age = 30)");
            shell.execute("""
                    rule "adult"
                    when
                        $p : Person(age >= 18)
                    then
                        insertLogical(new Adult());
                    end
                    """);
            shell.ruleBase().session().fireAllRules();

            Outcome.FactsListed first = (Outcome.FactsListed) shell.execute("/facts").orElseThrow();
            Outcome.FactsListed second = (Outcome.FactsListed) shell.execute("/facts").orElseThrow();

            int adultIdFirst = first.rows().stream()
                    .filter(row -> row.typeName().equals("Adult")).findFirst().orElseThrow().handleId();
            int adultIdSecond = second.rows().stream()
                    .filter(row -> row.typeName().equals("Adult")).findFirst().orElseThrow().handleId();
            assertThat(adultIdSecond).isEqualTo(adultIdFirst);
        }

        private void declarePerson() {
            shell.execute("""
                    declare Person
                        name : String
                        age  : int
                    end
                    """);
        }
    }

    @Nested
    @DisplayName("/fire end to end - milestone review F5: argument parsing had "
            + "no test at any level before this class")
    class Fire {

        @Test
        @DisplayName("a non-numeric bound is a located NoOp naming the problem, never a silent "
                + "fallback to unbounded")
        void nonNumericBoundIsALocatedNoOp() {
            declarePersonAndAdultRule();
            shell.execute("/insert Person(name = \"Ann\", age = 30)");

            Outcome outcome = shell.execute("/fire abc").orElseThrow();

            assertThat(outcome).isInstanceOfSatisfying(Outcome.NoOp.class,
                    noOp -> assertThat(noOp.explanation()).contains("abc"));
            assertThat(shell.ruleBase().session().getObjects()).hasSize(1)
                    .as("a rejected bound must not have fired anything").allSatisfy(
                            fact -> assertThat(fact.getClass().getSimpleName()).isEqualTo("Person"));
        }

        @Test
        @DisplayName("a negative bound is a located NoOp, never silently treated as unbounded")
        void negativeBoundIsALocatedNoOp() {
            Outcome outcome = shell.execute("/fire -1").orElseThrow();

            assertThat(outcome).isInstanceOfSatisfying(Outcome.NoOp.class,
                    noOp -> assertThat(noOp.explanation()).contains("-1"));
        }

        @Test
        @DisplayName("a bound exactly equal to the number of eligible activations reports "
                + "limitReached, and a following /fire proves nothing actually remained "
                + "(milestone review F4/F5)")
        void boundExactlyMatchingEligibleActivationsReportsNothingRemains() {
            declarePersonAndAdultRule();
            shell.execute("/insert Person(name = \"Ann\", age = 30)");
            shell.execute("/insert Person(name = \"Bob\", age = 40)");

            Outcome exact = shell.execute("/fire 2").orElseThrow();
            assertThat(exact).isInstanceOfSatisfying(Outcome.RulesFired.class, fired -> {
                assertThat(fired.total()).isEqualTo(2);
                assertThat(fired.limitReached()).isTrue();
            });

            Outcome followUp = shell.execute("/fire").orElseThrow();
            assertThat(followUp).isInstanceOfSatisfying(Outcome.RulesFired.class,
                    fired -> assertThat(fired.total())
                            .as("the exact bound above left nothing pending")
                            .isZero());
        }

        @Test
        @DisplayName("a consequence's own println is captured into the Outcome, and "
                + "never reaches the real System.out directly any more")
        void consequenceOutputIsCapturedNotLeaked() throws Exception {
            shell.execute("""
                    declare Person
                        name : String
                        age  : int
                    end
                    """);
            shell.execute("""
                    rule "adult"
                    when
                        $p : Person(age >= 18)
                    then
                        System.out.println("Ann is an adult");
                    end
                    """);
            shell.execute("/insert Person(name = \"Ann\", age = 30)");

            java.io.PrintStream originalOut = System.out;
            java.io.ByteArrayOutputStream sideChannel = new java.io.ByteArrayOutputStream();
            System.setOut(new java.io.PrintStream(sideChannel, true, java.nio.charset.StandardCharsets.UTF_8));
            Outcome outcome;
            try {
                outcome = shell.execute("/fire").orElseThrow();
            } finally {
                System.setOut(originalOut);
            }

            assertThat(sideChannel.toString(java.nio.charset.StandardCharsets.UTF_8)).isEmpty();
            assertThat(outcome).isInstanceOfSatisfying(Outcome.RulesFired.class,
                    fired -> assertThat(fired.consequenceOutput()).contains("Ann is an adult"));
        }

        private void declarePersonAndAdultRule() {
            shell.execute("""
                    declare Person
                        name : String
                        age  : int
                    end
                    """);
            shell.execute("""
                    rule "adult"
                    when
                        $p : Person(age >= 18)
                    then
                        // no-op consequence: only the firing count matters here
                    end
                    """);
        }

        @Test
        @DisplayName("/fire --agenda-group focuses only that group - a rule in a "
                + "different group, matching the same fact, does not fire")
        void agendaGroupFocusesOnlyThatGroup() {
            declarePerson();
            shell.execute("""
                    rule "validate"
                        agenda-group "validate"
                    when
                        $p : Person(age >= 18)
                    then
                    end
                    """);
            shell.execute("""
                    rule "price"
                        agenda-group "price"
                    when
                        $p : Person(age >= 18)
                    then
                    end
                    """);
            shell.execute("/insert Person(name = \"Ann\", age = 30)");

            Outcome outcome = shell.execute("/fire --agenda-group validate").orElseThrow();

            assertThat(outcome).isInstanceOfSatisfying(Outcome.AgendaGroupFired.class, fired -> {
                assertThat(fired.group()).isEqualTo("validate");
                assertThat(fired.total()).isEqualTo(1);
                assertThat(fired.byRule()).extracting(Outcome.RuleFiring::ruleName).containsExactly("validate");
            });
            assertThat(shell.execute("/fire").orElseThrow()).isInstanceOfSatisfying(Outcome.RulesFired.class,
                    rulesFired -> assertThat(rulesFired.total())
                            .as("\"price\" never had focus and so never fired")
                            .isZero());
        }

        @Test
        @DisplayName("focusing a group no rule declares is a warning, and nothing fires")
        void unknownAgendaGroupIsAWarningAndNothingFires() {
            declarePersonAndAdultRule();
            shell.execute("/insert Person(name = \"Ann\", age = 30)");

            Outcome outcome = shell.execute("/fire --agenda-group nosuchgroup").orElseThrow();

            assertThat(outcome).isInstanceOfSatisfying(Outcome.NoOp.class,
                    noOp -> assertThat(noOp.explanation()).contains("nosuchgroup"));
            assertThat(shell.execute("/fire").orElseThrow()).isInstanceOfSatisfying(Outcome.RulesFired.class,
                    rulesFired -> assertThat(rulesFired.total())
                            .as("the default group's own eligible rule is untouched by the refusal above")
                            .isEqualTo(1));
        }

        private void declarePerson() {
            shell.execute("""
                    declare Person
                        name : String
                        age  : int
                    end
                    """);
        }
    }

    @Nested
    @DisplayName("/agenda end to end")
    class Agenda {

        @Test
        @DisplayName("no rule, no fact: an empty agenda")
        void emptyAgendaWhenNothingIsPending() {
            Outcome outcome = shell.execute("/agenda").orElseThrow();

            assertThat(outcome).isInstanceOfSatisfying(Outcome.AgendaListed.class,
                    listed -> assertThat(listed.groups()).isEmpty());
        }

        @Test
        @DisplayName("a pending activation in the default group renders as MAIN, naming the "
                + "rule and the fact it matched")
        void pendingActivationInTheDefaultGroupIsListedAsMain() {
            shell.execute("""
                    declare Person
                        name : String
                        age  : int
                    end
                    """);
            shell.execute("""
                    rule "adult"
                    when
                        $p : Person(age >= 18)
                    then
                    end
                    """);
            shell.execute("/insert Person(name = \"Ann\", age = 30)");

            Outcome outcome = shell.execute("/agenda").orElseThrow();

            assertThat(outcome).isInstanceOfSatisfying(Outcome.AgendaListed.class, listed -> {
                assertThat(listed.groups()).hasSize(1);
                Outcome.PendingActivationGroup main = listed.groups().get(0);
                assertThat(main.group()).isEqualTo("MAIN");
                assertThat(main.activations()).hasSize(1);
                assertThat(main.activations().get(0).ruleName()).isEqualTo("adult");
                assertThat(main.activations().get(0).matchedFacts().get(0)).contains("Ann");
            });
        }

        @Test
        @DisplayName("firing clears the activation from the agenda")
        void firingClearsTheActivation() {
            shell.execute("""
                    declare Person
                        name : String
                        age  : int
                    end
                    """);
            shell.execute("""
                    rule "adult"
                    when
                        $p : Person(age >= 18)
                    then
                    end
                    """);
            shell.execute("/insert Person(name = \"Ann\", age = 30)");
            shell.execute("/fire");

            Outcome outcome = shell.execute("/agenda").orElseThrow();

            assertThat(outcome).isInstanceOfSatisfying(Outcome.AgendaListed.class,
                    listed -> assertThat(listed.groups()).isEmpty());
        }

        @Test
        @DisplayName("a grouped rule's own pending activation is listed under its own group "
                + "name, not MAIN, before it is ever focused")
        void groupedRuleActivationIsListedUnderItsOwnGroup() {
            shell.execute("""
                    declare Person
                        name : String
                        age  : int
                    end
                    """);
            shell.execute("""
                    rule "validate"
                        agenda-group "validate"
                    when
                        $p : Person(age >= 18)
                    then
                    end
                    """);
            shell.execute("/insert Person(name = \"Ann\", age = 30)");

            Outcome outcome = shell.execute("/agenda").orElseThrow();

            assertThat(outcome).isInstanceOfSatisfying(Outcome.AgendaListed.class, listed -> {
                assertThat(listed.groups()).hasSize(1);
                assertThat(listed.groups().get(0).group()).isEqualTo("validate");
                assertThat(listed.groups().get(0).activations()).hasSize(1);
            });
        }
    }

    @Nested
    @DisplayName("/query end to end")
    class Query {

        @Test
        @DisplayName("one bound field, through the real command")
        void oneBoundFieldThroughTheRealCommand() {
            declarePerson();
            shell.execute("/insert Person(name = \"Ann\", age = 30)");

            Outcome result = shell.execute("/query Person($n : name, age > 25)").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.QueryResult.class, queryResult -> {
                assertThat(queryResult.columns()).containsExactly("$n");
                assertThat(queryResult.rows()).hasSize(1);
                assertThat(queryResult.rows().get(0).cells())
                        .containsExactly(new Outcome.FieldValue("$n", "\"Ann\""));
            });
        }

        @Test
        @DisplayName("a whole-fact binding renders as the same assignment-notation literal /insert and /facts use")
        void wholeFactBindingRendersAsTheAssignmentLiteral() {
            declarePerson();
            shell.execute("/insert Person(name = \"Ann\", age = 30)");

            Outcome result = shell.execute("/query $p : Person(age > 25)").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.QueryResult.class,
                    queryResult -> assertThat(queryResult.rows().get(0).cells())
                            .containsExactly(new Outcome.FieldValue("$p", "Person(name=\"Ann\", age=30)")));
        }

        @Test
        @DisplayName("a whole-fact binding of a zero-field declared type renders as Type(), the "
                + "same notation /insert and /facts use - not the engine's own toString "
                + "(milestone review F6)")
        void zeroFieldDeclaredTypeRendersTheSameNotationEverywhere() {
            shell.execute("declare Adult\nend\n");
            Outcome inserted = shell.execute("/insert new Adult()").orElseThrow();
            assertThat(inserted).isInstanceOfSatisfying(Outcome.Inserted.class,
                    i -> assertThat(i.fields()).isEmpty());

            Outcome result = shell.execute("/query $a : Adult()").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.QueryResult.class,
                    queryResult -> assertThat(queryResult.rows().get(0).cells())
                            .as("the same Type() notation /insert's own echo just used, not "
                                    + "Adult(  ) (the engine's generated toString)")
                            .containsExactly(new Outcome.FieldValue("$a", "Adult()")));
        }

        @Test
        @DisplayName("a blank argument is a located NoOp, never a silent unbounded query")
        void aBlankArgumentIsALocatedNoOp() {
            Outcome result = shell.execute("/query").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.NoOp.class,
                    noOp -> assertThat(noOp.explanation()).contains("/query"));
        }

        @Test
        @DisplayName("a malformed pattern is rejected with a diagnostic located in the user's "
                + "own text - not the engine's, which carries an extra header line /query itself generates")
        void aMalformedPatternIsLocatedInTheUsersOwnText() {
            declarePerson();

            Outcome result = shell.execute("/query Persn(age > 25)").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.Rejected.class, rejected -> {
                assertThat(rejected.diagnostics()).singleElement().satisfies(d -> {
                    assertThat(d.snippetId()).as("an ad-hoc query is never a Snippet").isNull();
                    assertThat(d.line()).isEqualTo(1);
                    assertThat(d.sourceLine()).isEqualTo("Persn(age > 25)");
                });
            });
        }

        @Test
        @DisplayName("no /query variant changes working memory, the rule base, or a following query")
        void queryNeverMutatesTheSessionOrLeavesResidue() {
            declarePerson();
            shell.execute("/insert Person(name = \"Ann\", age = 30)");
            long before = shell.ruleBase().session().getFactCount();

            shell.execute("/query Person($n : name, age > 25)");
            shell.execute("/query Persn(age > 25)");

            assertThat(shell.ruleBase().session().getFactCount()).isEqualTo(before);
            Outcome laterResult = shell.execute("/query Person($n : name)").orElseThrow();
            assertThat(laterResult).isInstanceOf(Outcome.QueryResult.class);
        }

        private void declarePerson() {
            shell.execute("""
                    declare Person
                        name : String
                        age  : int
                    end
                    """);
        }
    }

    @Nested
    @DisplayName("/query [--wrap|--vertical] <patterns>")
    class QueryLayoutFlags {

        @Test
        @DisplayName("no flag selects Layout.TABLE, today's own behavior, byte for byte")
        void noFlagSelectsTable() {
            declarePerson();
            shell.execute("/insert Person(name = \"Ann\", age = 30)");

            Outcome result = shell.execute("/query Person($n : name, age > 25)").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.QueryResult.class,
                    queryResult -> assertThat(queryResult.layout()).isEqualTo(Outcome.Layout.TABLE));
        }

        @Test
        @DisplayName("--wrap selects Layout.WRAP")
        void wrapSelectsWrap() {
            declarePerson();
            shell.execute("/insert Person(name = \"Ann\", age = 30)");

            Outcome result = shell.execute("/query --wrap Person($n : name, age > 25)").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.QueryResult.class,
                    queryResult -> assertThat(queryResult.layout()).isEqualTo(Outcome.Layout.WRAP));
        }

        @Test
        @DisplayName("--vertical selects Layout.VERTICAL")
        void verticalSelectsVertical() {
            declarePerson();
            shell.execute("/insert Person(name = \"Ann\", age = 30)");

            Outcome result = shell.execute("/query --vertical Person($n : name, age > 25)").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.QueryResult.class,
                    queryResult -> assertThat(queryResult.layout()).isEqualTo(Outcome.Layout.VERTICAL));
        }

        @Test
        @DisplayName("both flags together is a located NoOp naming the conflict, never \"last one wins\"")
        void bothFlagsTogetherIsANoOp() {
            declarePerson();

            Outcome result = shell.execute("/query --wrap --vertical Person(age > 25)").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.NoOp.class,
                    noOp -> assertThat(noOp.explanation()).contains("--wrap").contains("--vertical"));
        }

        @Test
        @DisplayName("a flag with no patterns following is still a located NoOp naming the problem, "
                + "not a silent re-run of anything")
        void aFlagWithNoPatternsIsStillANoOp() {
            Outcome result = shell.execute("/query --wrap").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.NoOp.class,
                    noOp -> assertThat(noOp.explanation()).contains("/query"));
        }

        @Test
        @DisplayName("a malformed pattern under --vertical is still rejected, and the session is unchanged")
        void aMalformedPatternUnderVerticalIsStillRejected() {
            declarePerson();

            Outcome result = shell.execute("/query --vertical Persn(age > 25)").orElseThrow();

            assertThat(result).isInstanceOf(Outcome.Rejected.class);
            Outcome laterResult = shell.execute("/query Person(age > 25)").orElseThrow();
            assertThat(laterResult)
                    .as("the rejected, flagged query did not poison a later, unrelated one")
                    .isInstanceOf(Outcome.QueryResult.class);
        }

        private void declarePerson() {
            shell.execute("""
                    declare Person
                        name : String
                        age  : int
                    end
                    """);
        }
    }

    @Test
    @DisplayName("execute never throws for user input, even input that is neither a command "
            + "nor a recognized DRL construct")
    void executeNeverThrowsForUnrecognizedInput() {
        assertThatCode(() -> {
            Optional<Outcome> result = shell.execute("banana");
            // bare, unrecognized input now reports Outcome.NotADefinition (naming
            // /eval as the escape hatch) rather than a generic, suppressible NoOp.
            assertThat(result.orElseThrow()).isInstanceOf(Outcome.NotADefinition.class);
        }).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("a declare block with no extractable type name is rejected rather than "
            + "reaching the engine at all, and never throws")
    void aNamelessDeclareIsRejectedRatherThanThrowing() {
        Optional<Outcome> result = shell.execute("""
                declare
                end
                """);

        assertThat(result.orElseThrow()).isInstanceOfSatisfying(Outcome.Rejected.class,
                rejected -> assertThat(rejected.diagnostics())
                        .singleElement()
                        .satisfies(d -> assertThat(d.snippetId())
                                .as("nothing was ever submitted to the engine for this")
                                .isNull()));
    }

    @Test
    @DisplayName("--quiet is Shell's caller's concern, not execute's: Defined always carries "
            + "the full Outcome, unsuppressed")
    void executeItselfNeverSuppressesConfirmations() {
        // TextRenderer owns --quiet suppression at render time; Shell.execute's job is
        // only to report what happened, which is always the full Outcome.
        List<Outcome> outcomes = List.of(shell.execute("""
                declare Person
                    name : String
                end
                """).orElseThrow());

        assertThat(outcomes).allSatisfy(o -> assertThat(o).isInstanceOf(Outcome.Defined.class));
    }

    @Test
    @DisplayName("milestone-working-memory.adoc's own end-to-end scenario: declare a type, "
            + "insert two facts, define a rule, fire, and read the query results as a table - "
            + "entirely through the public command surface, no test-only seam")
    void milestoneEndToEndThroughThePublicCommandSurface() {
        shell.execute("""
                declare Person
                    name : String
                    age  : int
                end
                """);
        shell.execute("/insert Person(name = \"Ann\", age = 30)");
        shell.execute("/insert Person(name = \"Bob\", age = 12)");
        Outcome ruleOutcome = shell.execute("""
                rule "adult"
                when
                    $p : Person(age >= 18)
                then
                    System.out.println($p.getName() + " is an adult");
                end
                """).orElseThrow();
        assertThat(ruleOutcome).isInstanceOf(Outcome.Defined.class);

        Outcome fireOutcome = shell.execute("/fire").orElseThrow();
        assertThat(fireOutcome).isInstanceOfSatisfying(Outcome.RulesFired.class,
                fired -> assertThat(fired.total()).isEqualTo(1));

        Outcome queryOutcome = shell.execute("/query Person($n : name, $a : age)").orElseThrow();
        assertThat(queryOutcome).isInstanceOfSatisfying(Outcome.QueryResult.class, result -> {
            assertThat(result.columns()).containsExactly("$n", "$a");
            assertThat(result.rows()).hasSize(2);
        });

        String rendered = TextRenderer.render(queryOutcome,
                new TextRenderer.Options(false, false, TextRenderer.DEFAULT_TABLE_WIDTH))
                .orElseThrow();
        assertThat(rendered).as("a readable, aligned table")
                .contains("$n").contains("$a").contains("2 row(s)");
    }

    @Test
    @DisplayName("milestone-correcting-a-scenario.adoc's own end-to-end scenario: insert a "
            + "fact, fire, correct it with /update and see the rule react to the new value, "
            + "then delete it by pattern and see the rule stop matching - entirely through "
            + "the public command surface, no test-only seam")
    void correctingAScenarioEndToEndThroughThePublicCommandSurface() {
        shell.execute("""
                declare Person
                    name : String
                    age  : int
                end
                """);
        shell.execute("""
                rule "adult"
                when
                    $p : Person(age >= 18)
                then
                end
                """);
        shell.execute("/insert Person(name = \"Ann\", age = 17)");

        assertThat(shell.execute("/fire").orElseThrow()).isInstanceOfSatisfying(
                Outcome.RulesFired.class, fired -> assertThat(fired.total())
                        .as("Ann is still a minor")
                        .isZero());

        Outcome updateOutcome =
                shell.execute("/update $1 Person(name = \"Ann\", age = 18)").orElseThrow();
        assertThat(updateOutcome).isInstanceOf(Outcome.FactReplaced.class);

        assertThat(shell.execute("/fire").orElseThrow()).isInstanceOfSatisfying(
                Outcome.RulesFired.class, fired -> assertThat(fired.total())
                        .as("the rule reacts to the corrected value")
                        .isEqualTo(1));

        Outcome deleteOutcome = shell.execute("/delete Person(name == \"Ann\")").orElseThrow();
        assertThat(deleteOutcome).isInstanceOf(Outcome.Retracted.class);

        assertThat(shell.execute("/fire").orElseThrow()).isInstanceOfSatisfying(
                Outcome.RulesFired.class, fired -> assertThat(fired.total())
                        .as("addressed by pattern and gone - the rule stops matching")
                        .isZero());
    }

    @Nested
    @DisplayName("the reproduced defect, all six commands in one place")
    class MilestoneDefectRegression {

        @TempDir
        Path tempDir;

        @Test
        @DisplayName("/help, /list, /rules, /drop, /save and an unrecognized command all "
                + "answer for real - the exact sequence the milestone plan's own reproduction "
                + "found every one of returning \"is not implemented in this version\"")
        void everyCommandInTheMilestonesOwnReproductionAnswersForReal() throws Exception {
            shell.execute("declare Person\n    name : String\n    age  : int\nend");
            shell.execute("rule \"adult\"\nwhen\n    $p : Person(age >= 18)\nthen\nend");
            shell.execute("/insert Person(name = \"Ann\", age = 30)");

            assertThat(shell.execute("/help").orElseThrow()).isInstanceOf(Outcome.CommandsListed.class);

            assertThat(shell.execute("/list").orElseThrow()).isInstanceOfSatisfying(
                    Outcome.SnippetsListed.class, listed -> assertThat(listed.snippets()).hasSize(2));

            assertThat(shell.execute("/rules").orElseThrow()).isInstanceOfSatisfying(
                    Outcome.RulesOverview.class, overview -> assertThat(overview.rules()).hasSize(1));

            assertThat(shell.execute("/drop 2").orElseThrow()).isInstanceOf(Outcome.Dropped.class);

            Path target = tempDir.resolve("scenario.drl");
            assertThat(shell.execute("/save " + target).orElseThrow()).isInstanceOfSatisfying(
                    Outcome.Saved.class, saved -> assertThat(saved.count()).isEqualTo(1));
            assertThat(Files.readString(target)).contains("declare Person");

            assertThat(shell.execute("/lst").orElseThrow()).isInstanceOfSatisfying(
                    Outcome.UnknownCommand.class, unknown -> assertThat(unknown.suggestions()).contains("list"));
        }
    }

    @Nested
    @DisplayName("imports")
    class Imports {

        @Test
        @DisplayName("an unterminated import is submitted at end of line, never buffered")
        void anUnterminatedImportIsNeverBuffered() {
            Optional<Outcome> result = shell.execute("import java.util.Date");

            assertThat(result).isPresent();
            assertThat(result.orElseThrow()).isInstanceOfSatisfying(Outcome.Imported.class,
                    imported -> {
                        assertThat(imported.name()).isEqualTo("Date");
                        assertThat(imported.fullyQualifiedName()).isEqualTo("java.util.Date");
                    });
            assertThat(shell.isPending()).isFalse();
        }

        @Test
        @DisplayName("re-importing the same type supersedes the snippet and says nothing moved")
        void reImportingTheSameTypeSupersedes() {
            shell.execute("import java.util.Date");

            assertThat(shell.execute("import java.util.Date;").orElseThrow())
                    .isInstanceOf(Outcome.Reimported.class);
        }

        @Test
        @DisplayName("rebinding a simple name is refused, nothing is recorded, and the "
                + "session is unchanged")
        void rebindingASimpleNameIsRefused() {
            shell.execute("import java.util.Date");

            Outcome refused = shell.execute("import java.sql.Date").orElseThrow();

            assertThat(refused).isInstanceOfSatisfying(Outcome.ImportRebindingRefused.class,
                    r -> assertThat(r.boundFullyQualifiedName()).isEqualTo("java.util.Date"));
            assertThat(shell.execute("/list").orElseThrow()).isInstanceOfSatisfying(
                    Outcome.SnippetsListed.class,
                    listed -> assertThat(listed.snippets()).hasSize(1));
        }

        @Test
        @DisplayName("the refusal reads every import ever installed, so a DROPPED import still holds its binding - "
                + "removing the resource never releases it")
        void aDroppedImportStillHoldsItsBinding() {
            shell.execute("import java.util.Date");
            assertThat(shell.execute("/drop import Date").orElseThrow()).isInstanceOf(Outcome.Dropped.class);

            assertThat(shell.execute("import java.sql.Date").orElseThrow())
                    .isInstanceOf(Outcome.ImportRebindingRefused.class);
        }

        @Test
        @DisplayName("an unresolvable import records nothing and its diagnostic points at "
                + "/classpath add")
        void anUnresolvableImportRecordsNothing() {
            Outcome outcome = shell.execute("import com.nowhere.Missing").orElseThrow();

            assertThat(outcome).isInstanceOfSatisfying(Outcome.Rejected.class,
                    rejected -> assertThat(rejected.diagnostics())
                            .singleElement()
                            .satisfies(diagnostic -> assertThat(diagnostic.message())
                                    .contains("com.nowhere.Missing")
                                    .contains("cannot be resolved")
                                    .contains("/classpath add")));
            assertThat(shell.execute("/list --all").orElseThrow()).isInstanceOfSatisfying(
                    Outcome.SnippetsListed.class,
                    listed -> assertThat(listed.snippets()).isEmpty());
        }

        @Test
        @DisplayName("two static imports of the same member name both install - the binding is about types, and a static "
                + "import names a member")
        void staticImportsAreExemptFromTheBinding() {
            assertThat(shell.execute("import static java.lang.Math.max").orElseThrow())
                    .isInstanceOf(Outcome.Imported.class);

            assertThat(shell.execute("import static java.lang.Integer.max").orElseThrow())
                    .isInstanceOf(Outcome.Imported.class);
        }

        @Test
        @DisplayName("/types resolves an imported type through the SESSION classloader, so it "
                + "reports fields even when the session has no declared type at all")
        void typesResolvesAnImportedTypeWithNoDeclaredTypePresent() {
            shell.execute("import java.util.GregorianCalendar");

            assertThat(shell.execute("/types").orElseThrow()).isInstanceOfSatisfying(
                    Outcome.TypesListed.class, listed -> assertThat(listed.types())
                            .singleElement()
                            .satisfies(type -> {
                                assertThat(type.name()).isEqualTo("GregorianCalendar");
                                assertThat(type.origin()).isEqualTo(Outcome.TypeOrigin.IMPORTED);
                                // The declared-type classloader falls back to this project's own
                                // when nothing is declared, and cannot see the session classpath;
                                // that fallback used to leave this list empty.
                                assertThat(type.fields()).isNotEmpty();
                            }));
        }

        @Test
        @DisplayName("a static import is not listed by /types - it names a member, not a type")
        void aStaticImportIsNotListedByTypes() {
            shell.execute("import static java.lang.Math.max");

            assertThat(shell.execute("/types").orElseThrow()).isInstanceOfSatisfying(
                    Outcome.TypesListed.class, listed -> assertThat(listed.types()).isEmpty());
        }
    }

    @Nested
    @DisplayName("every command reaches the rule base that is live now")
    class SessionSupplierIndirection {

        /**
         * The only check worth running: <em>drive</em> every command after a swap. Reading the
         * constructor proves nothing - a supplier dereferenced once at construction is
         * indistinguishable from a value at the call site.
         *
         * <p>This is a hostile test by construction. {@code replaceRuleBase} <em>disposes</em> what
         * it discards, so a command still holding the old {@code KieSession} does not quietly
         * address a session nobody reads (which is what actually happens if the old rule base is
         * merely dropped): it throws
         * {@code IllegalStateException: This session was previously disposed}. Every command below
         * that held a value fails loudly, one at a time, until it is converted.
         *
         * <p>The session is rebuilt from scratch after the swap rather than replayed: the swap
         * deliberately repairs neither {@code SnippetStore} nor {@code FactHandleRegistry} , so
         * this test addresses only facts it inserts <em>after</em> the swap.
         */
        @Test
        @DisplayName("the indirection's own first failing test: every command that held a "
                + "KieSession or a RuleBase value is driven after the rule base is replaced")
        void everyCommandReachesTheReplacedRuleBase(@TempDir Path classpathDir) {
            shell.execute("""
                    declare Person
                        name : String
                        age  : int
                    end
                    """);
            shell.execute("/insert Person(name = \"Ann\", age = 30)");

            shell.replaceRuleBase();

            // Nothing of the old rule base survives the swap: the declared type is gone with it.
            assertThat(shell.ruleBase().factType("Person").orElse(null))
                    .as("a fresh rule base knows nothing of the discarded one's types")
                    .isNull();

            // Rebuild a session's worth of work through the ordinary path - Shell's own submit
            // route, which reads the field rather than a captured reference, and so has never
            // been part of the defect. A *new* type name, deliberately: SnippetStore is not
            // repaired by the swap, so redeclaring Person would report
            // TypeRedefined against a snippet the live rule base has never heard of, and
            // asserting on that would pin down incoherent state this refactor does not own.
            assertThat(shell.execute("""
                    declare Customer
                        name : String
                        age  : int
                    end
                    """).orElseThrow()).isInstanceOf(Outcome.Defined.class);
            assertThat(shell.execute("""
                    rule "adult"
                    when
                        Customer(age >= 18)
                    then
                        System.out.println("adult");
                    end
                    """).orElseThrow()).isInstanceOf(Outcome.Defined.class);

            // InsertCommand
            assertThat(shell.execute("/insert Customer(name = \"Bea\", age = 41)").orElseThrow())
                    .isInstanceOf(Outcome.Inserted.class);

            // FactsCommand - and the count proves it read the new session, not the old one,
            // which still holds Ann.
            assertThat(shell.execute("/facts").orElseThrow()).isInstanceOfSatisfying(
                    Outcome.FactsListed.class, listed -> assertThat(listed.rows())
                            .as("only the fact inserted after the swap is live")
                            .hasSize(1));

            // FireCommand
            assertThat(shell.execute("/fire").orElseThrow()).isInstanceOfSatisfying(
                    Outcome.RulesFired.class, fired -> assertThat(fired.total()).isEqualTo(1));

            // QueryCommand
            assertThat(shell.execute("/query Customer($n : name)").orElseThrow())
                    .isInstanceOf(Outcome.QueryResult.class);

            // UpdateCommand. $2, not $1: FactHandleRegistry survives the swap unrepaired, so Ann's
            // pre-swap handle still holds $1 and still resolves to nothing. /reset owns that;
            // addressing $2 keeps this test about the indirection.
            assertThat(shell.execute("/update $2 Customer(name = \"Bea\", age = 42)").orElseThrow())
                    .isInstanceOf(Outcome.FactReplaced.class);

            // ClasspathCommand - its probe builds the current snippet set, so it addresses the
            // live rule base twice over.
            assertThat(shell.execute("/classpath add " + classpathDir).orElseThrow())
                    .isInstanceOf(Outcome.ClasspathExtended.class);

            // RulesCommand and TypesCommand, through RuleBaseInspector - already suppliers, and
            // stale all the same until their binding is re-pointed at the holder.
            assertThat(shell.execute("/rules").orElseThrow()).isInstanceOfSatisfying(
                    Outcome.RulesOverview.class, overview -> assertThat(overview.rules()).hasSize(1));
            assertThat(shell.execute("/types").orElseThrow()).isInstanceOfSatisfying(
                    Outcome.TypesListed.class, listed -> assertThat(listed.types())
                            .extracting(Outcome.TypeSummary::name).containsExactly("Customer"));

            // DeleteCommand
            assertThat(shell.execute("/delete $2").orElseThrow())
                    .isInstanceOf(Outcome.Retracted.class);

            // DropCommand - by name, against the rule base that is live now. No confirmation:
            // dropping a rule retracts no facts, so the confirmation prompt never arises.
            assertThat(shell.execute("/drop rule \"adult\"").orElseThrow())
                    .isInstanceOf(Outcome.Dropped.class);
        }
    }
    @Nested
    @DisplayName("a fact id can outlive its fact, and no command may crash on one")
    class HandleOutlivingItsFact {

        /**
         * The state neither /update's nor /delete's "reject an unknown handle" scenario had ever
         * been written for, though both their wordings cover it - "unknown <em>or has been
         * retracted</em>", "an id that is not live". A rule's own consequence calls {@code
         * delete($p)}; the fact goes; {@code FactHandleRegistry} keeps mapping
         * {@code $1} to a handle {@code getObject} now answers {@code null} for, because
         * {@code reconcile} only ever adds.
         *
         * <p>Before the fix, {@code /update $1} and {@code /delete $1} both threw a raw
         * {@code NullPointerException} that escaped {@code Shell.execute} and killed the shell -
         * every definition and every surviving fact with it. These tests assert the rejection; that
         * they reach an assertion at all is what asserts the survival.
         */
        private void reapAnnLeavingBob() {
            shell.execute("""
                    declare Person
                        name : String
                        age  : int
                    end
                    """);
            shell.execute("/insert Person(name = \"Ann\", age = 30)");
            shell.execute("/insert Person(name = \"Bob\", age = 12)");
            shell.execute("""
                    rule "reap"
                    when
                        $p : Person(age > 18)
                    then
                        delete($p);
                    end
                    """);
            shell.execute("/fire");
        }

        @Test
        @DisplayName("/update names the dead id as unknown or retracted, and changes nothing")
        void updateRejectsADeadHandle() {
            reapAnnLeavingBob();

            assertThat(shell.execute("/update $1 Person(name = \"Zed\", age = 5)").orElseThrow())
                    .isInstanceOfSatisfying(Outcome.Rejected.class,
                            rejected -> assertThat(rejected.diagnostics()).singleElement()
                                    .satisfies(d -> assertThat(d.message())
                                            .contains("$1")
                                            .contains("unknown or has been retracted")));

            assertThat(shell.execute("/facts").orElseThrow()).isInstanceOfSatisfying(
                    Outcome.FactsListed.class, listed -> assertThat(listed.rows())
                            .extracting(Outcome.FactRow::handleId).containsExactly(2));
        }

        @Test
        @DisplayName("/delete names the dead id and leaves the surviving fact untouched")
        void deleteRejectsADeadHandle() {
            reapAnnLeavingBob();

            assertThat(shell.execute("/delete $1").orElseThrow())
                    .isInstanceOfSatisfying(Outcome.Rejected.class,
                            rejected -> assertThat(rejected.diagnostics()).singleElement()
                                    .satisfies(d -> assertThat(d.message())
                                            .contains("$1")
                                            .contains("unknown or have been retracted")));

            assertThat(shell.execute("/facts $2").orElseThrow())
                    .as("the fact the reaping rule did not match is still addressable")
                    .isInstanceOf(Outcome.FactInspected.class);
        }

        @Test
        @DisplayName("/delete $1 $2 rejects the whole batch, retracting neither - the all-or-nothing discipline, reached "
                + "by a dead id rather than an unknown one")
        void aDeadHandleAmongSeveralRejectsTheWholeBatch() {
            reapAnnLeavingBob();

            assertThat(shell.execute("/delete $1 $2").orElseThrow()).isInstanceOf(Outcome.Rejected.class);
            assertThat(shell.execute("/facts $2").orElseThrow()).isInstanceOf(Outcome.FactInspected.class);
        }

        @Test
        @DisplayName("/delete --all counts what it retracted, not what the registry remembered")
        void deleteAllCountsOnlyLiveFacts() {
            reapAnnLeavingBob();

            assertThat(shell.execute("/delete --all").orElseThrow())
                    .isEqualTo(new Outcome.AllRetracted(1));
        }

        @Test
        @DisplayName("/delete --all also retracts a fact a rule's consequence inserted, which "
                + "never passed through the registry at all")
        void deleteAllIncludesAnEngineInsertedFact() {
            shell.execute("""
                    declare Person
                        name : String
                        age  : int
                    end
                    """);
            shell.execute("/insert Person(name = \"Ann\", age = 30)");
            shell.execute("""
                    rule "spawn"
                    when
                        Person(name == "Ann")
                    then
                        insert(new Person("Kid", 3));
                    end
                    """);
            shell.execute("/fire");

            assertThat(shell.execute("/delete --all").orElseThrow())
                    .isEqualTo(new Outcome.AllRetracted(2));
            assertThat(shell.execute("/facts").orElseThrow()).isInstanceOfSatisfying(
                    Outcome.FactsListed.class, listed -> assertThat(listed.rows()).isEmpty());
        }
    }

    @Nested
    @DisplayName("/reset")
    class Reset {

        @Test
        @DisplayName("/reset discards every snippet, empties "
                + "working memory, restarts fact-handle ids at $1, and reports 'Session reset.'")
        void fullResetWipesTheSessionBackToItsStartingState() {
            shell.execute("""
                    declare Person
                        name : String
                    end
                    """);
            shell.execute("/insert Person(name = \"Ann\")");

            Outcome result = shell.execute("/reset").orElseThrow();

            assertThat(result).isEqualTo(new Outcome.SessionReset(List.of()));
            assertThat(shell.execute("/list").orElseThrow()).isInstanceOfSatisfying(
                    Outcome.SnippetsListed.class, listed -> assertThat(listed.snippets()).isEmpty());
            assertThat(shell.execute("/facts").orElseThrow()).isInstanceOfSatisfying(
                    Outcome.FactsListed.class, listed -> assertThat(listed.rows()).isEmpty());
            assertThat(shell.ruleBase().factType("Person").orElse(null))
                    .as("the KieBase itself forgot the type, not merely SnippetStore")
                    .isNull();

            assertThat(shell.execute("""
                    declare Person
                        name : String
                    end
                    """).orElseThrow())
                    .as("an ordinary Defined, never a TypeRedefined against a snippet the "
                            + "fresh RuleBase has never heard of")
                    .isInstanceOf(Outcome.Defined.class);
            assertThat(shell.execute("/insert Person(name = \"Bob\")").orElseThrow())
                    .as("the first post-reset fact is $1 again")
                    .isInstanceOfSatisfying(
                            Outcome.Inserted.class, inserted -> assertThat(inserted.handleId()).isEqualTo(1));
        }

        @Test
        @DisplayName("the session classpath survives a full reset - a type on it still resolves in DRL afterward, not "
                + "merely still listed")
        void fullResetPreservesTheClasspath(@TempDir Path dir) {
            Path entry = dev.kierat.drlshell.fixtures.CompiledClasses.intoDirectory(
                    dir, "com.acme.reset.Order", """
                            package com.acme.reset;
                            public class Order {
                                private int total;
                                public int getTotal() { return total; }
                                public void setTotal(int total) { this.total = total; }
                            }
                            """);
            assertThat(shell.execute("/classpath add " + entry).orElseThrow())
                    .isInstanceOf(Outcome.ClasspathExtended.class);

            assertThat(shell.execute("/reset").orElseThrow()).isEqualTo(new Outcome.SessionReset(List.of()));

            assertThat(shell.execute("/classpath").orElseThrow()).isInstanceOfSatisfying(
                    Outcome.ClasspathListed.class,
                    listed -> assertThat(listed.entries()).contains(entry.toString()));
            assertThat(shell.execute("""
                    rule "big order"
                    when
                        com.acme.reset.Order(total > 100)
                    then
                    end
                    """).orElseThrow())
                    .as("the classloader fix must survive the swap: the type is still nameable in DRL")
                    .isInstanceOf(Outcome.Defined.class);
        }

        @Test
        @DisplayName("a fact id from before a full reset resolves as unknown, "
                + "never as a raw NullPointerException out of drools-core")
        void aPreResetHandleIsRejectedCleanlyAfterAFullReset() {
            shell.execute("""
                    declare Person
                        name : String
                    end
                    """);
            shell.execute("/insert Person(name = \"Ann\")");

            shell.execute("/reset");

            assertThat(shell.execute("/delete $1").orElseThrow())
                    .isInstanceOfSatisfying(Outcome.Rejected.class, rejected -> assertThat(
                            rejected.diagnostics().getFirst().message()).contains("unknown"));
        }

        @Test
        @DisplayName("a classpath entry deleted from disk mid-session does not end the shell - "
                + "US-50: the fresh rule base from a completed reset is usable, not merely a "
                + "non-throw")
        void resetSurvivesAClasspathEntryDeletedFromDisk(@TempDir Path parent) throws Exception {
            Path entry = parent.resolve("cptest");
            java.nio.file.Files.createDirectory(entry);
            assertThat(shell.execute("/classpath add " + entry).orElseThrow())
                    .isInstanceOf(Outcome.ClasspathExtended.class);
            java.nio.file.Files.delete(entry);

            assertThatNoException().isThrownBy(() -> shell.execute("/reset"));

            // Before US-50, /reset threw for this case and Shell.execute's backstop turned the
            // escaping exception into Outcome.InternalError - the swap never happened, and the
            // session left running was the pre-reset one. Now the swap does happen (the vanished
            // entry is dropped, not fatal), so this proves the *new* rule base is live and
            // usable, not merely that the old one survived a failed attempt.
            shell.execute("declare Person\n    name : String\nend");
            assertThat(shell.execute("/insert Person(name = \"Ann\")").orElseThrow())
                    .isInstanceOf(Outcome.Inserted.class);
        }

        @Test
        @DisplayName("US-50: a vanished classpath entry is dropped and named on the reset's own "
                + "outcome, and the reset completes rather than reaching Outcome.InternalError")
        void resetDropsAVanishedClasspathEntryAndNamesIt(@TempDir Path parent) throws IOException {
            Path entry = parent.resolve("cptest");
            Files.createDirectory(entry);
            assertThat(shell.execute("/classpath add " + entry).orElseThrow())
                    .isInstanceOf(Outcome.ClasspathExtended.class);
            Files.delete(entry);

            Outcome result = shell.execute("/reset").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.SessionReset.class,
                    reset -> assertThat(reset.dropped()).satisfiesExactly(dropped -> {
                        assertThat(dropped.path()).isEqualTo(entry.toString());
                        assertThat(dropped.reason()).isNotBlank();
                    }));
            assertThat(shell.execute("/classpath").orElseThrow()).isInstanceOfSatisfying(
                    Outcome.ClasspathListed.class, listed -> assertThat(listed.entries()).isEmpty());
        }

        @Test
        @DisplayName("US-50: an entry that exists but is no longer readable is dropped the same way")
        void resetDropsAnUnreadableClasspathEntry(@TempDir Path parent) throws IOException {
            Path entry = parent.resolve("unreadable");
            Files.createDirectory(entry);
            assertThat(shell.execute("/classpath add " + entry).orElseThrow())
                    .isInstanceOf(Outcome.ClasspathExtended.class);
            entry.toFile().setReadable(false);
            assumeTrue(!Files.isReadable(entry),
                    "this platform/user (e.g. root) cannot make a directory unreadable - skip");

            try {
                Outcome result = shell.execute("/reset").orElseThrow();

                assertThat(result).isInstanceOfSatisfying(Outcome.SessionReset.class,
                        reset -> assertThat(reset.dropped()).satisfiesExactly(dropped -> {
                            assertThat(dropped.path()).isEqualTo(entry.toString());
                            assertThat(dropped.reason()).isNotBlank();
                        }));
            } finally {
                entry.toFile().setReadable(true);
            }
        }

        @Test
        @DisplayName("US-50: only the entries that vanished are dropped - a survivor stays on "
                + "the fresh rule base's classloader")
        void replaceRuleBaseKeepsTheSurvivingEntry(@TempDir Path parent) throws IOException {
            Path vanished = parent.resolve("vanished");
            Path survivor = parent.resolve("survivor");
            Files.createDirectory(vanished);
            Files.createDirectory(survivor);
            assertThat(shell.execute("/classpath add " + vanished).orElseThrow())
                    .isInstanceOf(Outcome.ClasspathExtended.class);
            assertThat(shell.execute("/classpath add " + survivor).orElseThrow())
                    .isInstanceOf(Outcome.ClasspathExtended.class);
            Files.delete(vanished);

            List<Outcome.DroppedClasspathEntry> dropped = shell.replaceRuleBase();

            assertThat(dropped).extracting(Outcome.DroppedClasspathEntry::path)
                    .containsExactly(vanished.toString());
            assertThat(shell.execute("/classpath").orElseThrow()).isInstanceOfSatisfying(
                    Outcome.ClasspathListed.class,
                    listed -> assertThat(listed.entries()).containsExactly(survivor.toString()));
        }

        @Test
        @DisplayName("US-50: /reset --facts never touches the classpath, so nothing about it is "
                + "reported even when an entry has vanished")
        void factsOnlyResetNeverTouchesTheClasspath(@TempDir Path parent) throws IOException {
            Path entry = parent.resolve("cptest");
            Files.createDirectory(entry);
            assertThat(shell.execute("/classpath add " + entry).orElseThrow())
                    .isInstanceOf(Outcome.ClasspathExtended.class);
            Files.delete(entry);

            assertThat(shell.execute("/reset --facts").orElseThrow())
                    .isInstanceOf(Outcome.AllRetracted.class);
            assertThat(shell.execute("/classpath").orElseThrow()).isInstanceOfSatisfying(
                    Outcome.ClasspathListed.class,
                    listed -> assertThat(listed.entries()).containsExactly(entry.toString()));
        }

        @Test
        @DisplayName("--quiet suppresses the confirmation, like every other confirmation of a mutation")
        void quietSuppressesTheConfirmation() {
            TextRenderer.Options quiet = new TextRenderer.Options(false, true, TextRenderer.DEFAULT_TABLE_WIDTH);

            Outcome result = shell.execute("/reset").orElseThrow();

            assertThat(TextRenderer.render(result, quiet)).isEmpty();
        }

        @Test
        @DisplayName("/reset --facts retracts every live fact and restarts ids at $1, but "
                + "touches neither the rule base nor SnippetStore")
        void factsOnlyResetLeavesDefinitionsUntouched() {
            shell.execute("""
                    declare Person
                        name : String
                    end
                    """);
            shell.execute("""
                    rule "greet"
                    when
                        $p : Person(name != null)
                    then
                    end
                    """);
            shell.execute("/insert Person(name = \"Ann\")");
            FactType personBeforeReset = shell.ruleBase().factType("Person").orElse(null);

            Outcome result = shell.execute("/reset --facts").orElseThrow();

            assertThat(result).isEqualTo(new Outcome.AllRetracted(1));
            assertThat(shell.execute("/facts").orElseThrow()).isInstanceOfSatisfying(
                    Outcome.FactsListed.class, listed -> assertThat(listed.rows()).isEmpty());
            assertThat(shell.execute("/list").orElseThrow()).isInstanceOfSatisfying(
                    Outcome.SnippetsListed.class, listed -> assertThat(listed.snippets()).hasSize(2));
            assertThat(shell.ruleBase().factType("Person").orElse(null))
                    .as("nothing was rebuilt - the exact same generated Class, not merely an "
                            + "equal-looking one - deliberately not paid here")
                    .isSameAs(personBeforeReset);
            assertThat(shell.execute("/insert Person(name = \"Bob\")").orElseThrow())
                    .isInstanceOfSatisfying(
                            Outcome.Inserted.class, inserted -> assertThat(inserted.handleId()).isEqualTo(1));
        }

        @Test
        @DisplayName("/reset --facts also retracts a fact a rule's own consequence inserted, "
                + "which never passed through the registry at all")
        void factsOnlyResetIncludesAnEngineInsertedFact() {
            shell.execute("""
                    declare Person
                        name : String
                        age  : int
                    end
                    """);
            shell.execute("/insert Person(name = \"Ann\", age = 30)");
            shell.execute("""
                    rule "spawn"
                    when
                        Person(name == "Ann")
                    then
                        insert(new Person("Kid", 3));
                    end
                    """);
            shell.execute("/fire");

            assertThat(shell.execute("/reset --facts").orElseThrow())
                    .isEqualTo(new Outcome.AllRetracted(2));
            assertThat(shell.ruleBase().session().getFactCount()).isZero();
        }

        @Test
        @DisplayName("an unrecognized argument is a no-op naming what was given, the same "
                + "shape ClasspathCommand's own fallback uses")
        void anUnrecognizedArgumentIsANoOp() {
            assertThat(shell.execute("/reset bogus").orElseThrow()).isInstanceOfSatisfying(
                    Outcome.NoOp.class, noOp -> assertThat(noOp.explanation()).contains("bogus"));
        }
    }

    @Nested
    @DisplayName("define functions")
    class Functions {

        @Test
        @DisplayName("a complete function defines immediately, "
                + "reporting its name and parameter list as the signature")
        void definingAFunctionReportsItsSignature() {
            Outcome result = shell.execute("function int twice(int n) { return n * 2; }").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.Defined.class, defined -> {
                assertThat(defined.kind()).isEqualTo(SnippetKind.FUNCTION);
                assertThat(defined.name()).isEqualTo("twice");
                assertThat(defined.fields())
                        .extracting(Outcome.FieldSpec::name, Outcome.FieldSpec::type)
                        .containsExactly(org.assertj.core.groups.Tuple.tuple("n", "int"));
            });
        }

        @Test
        @DisplayName("a function with several parameters and a fully-qualified return type "
                + "reports every parameter, in order")
        void severalParametersAreReportedInOrder() {
            Outcome result = shell.execute(
                    "function java.util.List twoOf(int lo, String label) { return null; }").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.Defined.class,
                    defined -> assertThat(defined.fields())
                            .extracting(Outcome.FieldSpec::name, Outcome.FieldSpec::type)
                            .containsExactly(
                                    org.assertj.core.groups.Tuple.tuple("lo", "int"),
                                    org.assertj.core.groups.Tuple.tuple("label", "String")));
        }

        @Test
        @DisplayName("a parameterless function reports an empty parameter list, not an error")
        void aParameterlessFunctionReportsNoFields() {
            Outcome result = shell.execute("function int answer() { return 42; }").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.Defined.class,
                    defined -> assertThat(defined.fields()).isEmpty());
        }

        @Test
        @DisplayName("a function is callable from a rule defined afterward, in a separate submission")
        void aFunctionIsCallableFromALaterRule() {
            shell.execute("function int twice(int n) { return n * 2; }");
            shell.execute("""
                    declare Num
                        v : int
                    end
                    """);

            Outcome ruleResult = shell.execute("""
                    rule "r"
                    when
                        $n : Num()
                    then
                        System.out.println(twice($n.getV()));
                    end
                    """).orElseThrow();

            assertThat(ruleResult).isInstanceOf(Outcome.Defined.class);
        }

        @Test
        @DisplayName("redefining a function reports Replaced, naming both snippet ids")
        void redefiningAFunctionReportsReplaced() {
            Outcome.Defined first = (Outcome.Defined)
                    shell.execute("function int twice(int n) { return n * 2; }").orElseThrow();

            Outcome second =
                    shell.execute("function int twice(int n) { return n * 100; }").orElseThrow();

            assertThat(second).isInstanceOfSatisfying(Outcome.Replaced.class, replaced -> {
                assertThat(replaced.kind()).isEqualTo(SnippetKind.FUNCTION);
                assertThat(replaced.name()).isEqualTo("twice");
                assertThat(replaced.previousSnippetId()).isEqualTo(first.snippetId());
                assertThat(replaced.snippetId()).isNotEqualTo(first.snippetId());
            });
        }

        @Test
        @DisplayName("a fact already fired over does not re-fire "
                + "when the function it calls is redefined, through Shell end to end")
        void redefiningDoesNotRefireAnAlreadyMatchedFact() {
            shell.execute("function int twice(int n) { return n * 2; }");
            shell.execute("""
                    declare Num
                        v : int
                    end
                    """);
            shell.execute("""
                    rule "r"
                    when
                        $n : Num()
                    then
                        twice($n.getV());
                    end
                    """);
            shell.execute("/insert Num(v = 5)");
            assertThat(shell.execute("/fire").orElseThrow())
                    .isInstanceOfSatisfying(Outcome.RulesFired.class,
                            fired -> assertThat(fired.total()).isEqualTo(1));

            shell.execute("function int twice(int n) { return n * 100; }");

            assertThat(shell.execute("/fire").orElseThrow())
                    .as("the already-matched fact must not re-activate merely because the "
                            + "function it calls changed")
                    .isEqualTo(new Outcome.RulesFired(0, List.of(), false, ""));
        }

        @Test
        @DisplayName("a malformed function header is rejected with a located diagnostic, "
                + "never an uncaught exception")
        void aMalformedFunctionHeaderIsRejected() {
            assertThatCode(() -> shell.execute("function () { }"))
                    .as("execute never throws for user input")
                    .doesNotThrowAnyException();

            Outcome result = shell.execute("function () { }").orElseThrow();
            assertThat(result).isInstanceOf(Outcome.Rejected.class);
        }
    }

    @Nested
    @DisplayName("define named queries")
    class NamedQueries {

        @Test
        @DisplayName("a complete query defines immediately, "
                + "reporting its name and parameter list")
        void definingAQueryReportsItsSignature() {
            shell.execute("""
                    declare Person
                        name : String
                        age  : int
                    end
                    """);

            Outcome result = shell.execute(
                    "query \"adults\"(int minAge) $p : Person(age >= minAge) end").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.Defined.class, defined -> {
                assertThat(defined.kind()).isEqualTo(SnippetKind.QUERY);
                assertThat(defined.name()).isEqualTo("adults");
                assertThat(defined.fields())
                        .extracting(Outcome.FieldSpec::name, Outcome.FieldSpec::type)
                        .containsExactly(org.assertj.core.groups.Tuple.tuple("minAge", "int"));
            });
        }

        @Test
        @DisplayName("a parameterless query compiles with an empty parameter list, with or "
                + "without explicit parens")
        void aParameterlessQueryReportsNoFields() {
            shell.execute("""
                    declare Person
                        name : String
                    end
                    """);

            Outcome withParens =
                    shell.execute("query \"everyone\"() $p : Person() end").orElseThrow();
            assertThat(withParens).isInstanceOfSatisfying(Outcome.Defined.class,
                    defined -> assertThat(defined.fields()).isEmpty());

            Outcome withoutParens =
                    shell.execute("query \"everyoneElse\" $p : Person() end").orElseThrow();
            assertThat(withoutParens).isInstanceOfSatisfying(Outcome.Defined.class,
                    defined -> assertThat(defined.fields()).isEmpty());
        }

        @Test
        @DisplayName("a query with several parameters reports every parameter, in order")
        void severalParametersAreReportedInOrder() {
            shell.execute("""
                    declare Person
                        name : String
                        age  : int
                    end
                    """);

            Outcome result = shell.execute(
                    "query \"between\"(int lo, String label) $p : Person(age >= lo) end").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.Defined.class,
                    defined -> assertThat(defined.fields())
                            .extracting(Outcome.FieldSpec::name, Outcome.FieldSpec::type)
                            .containsExactly(
                                    org.assertj.core.groups.Tuple.tuple("lo", "int"),
                                    org.assertj.core.groups.Tuple.tuple("label", "String")));
        }

        @Test
        @DisplayName("redefining a query reports Replaced, naming both snippet ids")
        void redefiningAQueryReportsReplaced() {
            shell.execute("""
                    declare Person
                        name : String
                        age  : int
                    end
                    """);
            Outcome.Defined first = (Outcome.Defined) shell.execute(
                    "query \"adults\"(int minAge) $p : Person(age >= minAge) end").orElseThrow();

            Outcome second = shell.execute(
                    "query \"adults\"(int minAge) $p : Person(age >= minAge + 1) end").orElseThrow();

            assertThat(second).isInstanceOfSatisfying(Outcome.Replaced.class, replaced -> {
                assertThat(replaced.kind()).isEqualTo(SnippetKind.QUERY);
                assertThat(replaced.name()).isEqualTo("adults");
                assertThat(replaced.previousSnippetId()).isEqualTo(first.snippetId());
                assertThat(replaced.snippetId()).isNotEqualTo(first.snippetId());
            });
        }

        @Test
        @DisplayName("closed for the real caller: a fact inserted but never fired over, "
                + "then a query defined over it, does not double-count")
        void doesNotDoubleCountAnUnfiredFact() {
            shell.execute("""
                    declare Num
                        v : int
                    end
                    """);
            shell.execute("/insert Num(v = 5)");

            shell.execute("query \"all\"() $n : Num() end");

            // No public API returns raw QueryResults through Shell - the /query path already
            // asserts this at the outcome level. Here the observable proxy is that a rule added
            // afterward, matching the same fact, fires exactly once.
            Outcome ruleResult = shell.execute("""
                    rule "r"
                    when
                        $n : Num()
                    then
                        System.out.println("FIRED");
                    end
                    """).orElseThrow();
            assertThat(ruleResult).isInstanceOf(Outcome.Defined.class);

            assertThat(shell.execute("/fire").orElseThrow())
                    .isInstanceOfSatisfying(Outcome.RulesFired.class,
                            fired -> assertThat(fired.total()).isEqualTo(1));
        }

        @Test
        @DisplayName("a malformed query header is rejected with a located diagnostic, never "
                + "an uncaught exception")
        void aMalformedQueryHeaderIsRejected() {
            assertThatCode(() -> shell.execute("query () $p : Object() end"))
                    .as("execute never throws for user input")
                    .doesNotThrowAnyException();

            Outcome result = shell.execute("query () $p : Object() end").orElseThrow();
            assertThat(result).isInstanceOf(Outcome.Rejected.class);
        }
    }

    @Nested
    @DisplayName("/eval")
    class Eval {

        @Test
        @DisplayName("/eval 2 + 2 evaluates to 4, and the "
                + "session is not modified")
        void evalArithmeticEvaluatesAndDoesNotModifyTheSession() {
            Outcome result = shell.execute("/eval 2 + 2").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.Evaluated.class,
                    evaluated -> assertThat(evaluated.rendered()).isEqualTo("4"));
            assertThat(shell.ruleBase().session().getFactCount())
                    .as("the story's own \"the session is not modified\"")
                    .isZero();
        }

        @Test
        @DisplayName("/eval calls a defined function directly")
        void evalCallsAFunction() {
            shell.execute("function int twice(int n) { return n * 2; }");

            Outcome result = shell.execute("/eval twice(21)").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.Evaluated.class,
                    evaluated -> assertThat(evaluated.rendered()).isEqualTo("42"));
        }

        @Test
        @DisplayName("/eval of a declared-type expression renders the full fact literal")
        void evalRendersADeclaredTypeAsItsLiteral() {
            shell.execute("""
                    declare Person
                        name : String
                        age  : int
                    end
                    """);

            Outcome result = shell.execute("/eval new Person(\"Ann\", 31)").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.Evaluated.class,
                    evaluated -> assertThat(evaluated.rendered())
                            .isEqualTo("Person(name=\"Ann\", age=31)"));
            assertThat(shell.ruleBase().session().getFactCount())
                    .as("evaluating never inserts what it constructs")
                    .isZero();
        }

        @Test
        @DisplayName("a syntax error is a located Rejected, not an uncaught exception")
        void evalSyntaxErrorIsRejected() {
            assertThatCode(() -> shell.execute("/eval 2 +"))
                    .as("execute never throws for user input")
                    .doesNotThrowAnyException();

            Outcome result = shell.execute("/eval 2 +").orElseThrow();
            assertThat(result).isInstanceOf(Outcome.Rejected.class);
        }

        @Test
        @DisplayName("a throwing function is reported as EvalFailed, naming the message")
        void evalThrowingFunctionIsReportedAsFailed() {
            shell.execute("function int boom() { throw new IllegalStateException(\"boom\"); }");

            Outcome result = shell.execute("/eval boom()").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.EvalFailed.class,
                    failed -> assertThat(failed.message()).contains("boom"));
        }

        @Test
        @DisplayName("an empty argument is a located no-op, naming the problem")
        void evalWithNoArgumentIsANoOp() {
            Outcome result = shell.execute("/eval").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.NoOp.class,
                    noOp -> assertThat(noOp.explanation()).contains("/eval"));
        }
    }

    @Nested
    @DisplayName("globals")
    class Globals {

        @Test
        @DisplayName("a first declaration in an empty session "
                + "reports GlobalDeclared with no invalidation")
        void firstDeclarationInAnEmptySessionInvalidatesNothing() {
            Outcome result = shell.execute("global java.util.List auditLog").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.GlobalDeclared.class, declared -> {
                assertThat(declared.name()).isEqualTo("auditLog");
                assertThat(declared.declaredType()).isEqualTo("java.util.List");
                assertThat(declared.rulesInvalidated()).isZero();
                assertThat(declared.queriesInvalidated()).isZero();
            });
        }

        @Test
        @DisplayName("a global declared with an active rule already present invalidates it, "
                + "even though that rule never references the global")
        void aGlobalDeclarationInvalidatesEveryActiveRuleRegardlessOfWhetherItUsesTheGlobal() {
            shell.execute("""
                    declare Person
                        name : String
                        age  : int
                    end
                    """);
            Outcome.Defined rule = (Outcome.Defined) shell.execute("""
                    rule "unrelated"
                    when
                        $p : Person()
                    then
                    end
                    """).orElseThrow();

            Outcome result = shell.execute("global java.util.List auditLog").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.GlobalDeclared.class,
                    declared -> assertThat(declared.rulesInvalidated()).isEqualTo(1));

            // The rewritten rule survives under a fresh snippet id, still active by name,
            // and there is still exactly one active RULE snippet, not two.
            assertThat(shell.execute("/list rules").orElseThrow())
                    .isInstanceOfSatisfying(Outcome.SnippetsListed.class, listed -> {
                        assertThat(listed.snippets()).hasSize(1);
                        assertThat(listed.snippets().get(0).id()).isNotEqualTo(rule.snippetId());
                    });
        }

        @Test
        @DisplayName("a global declared before a sibling rule genuinely crosses to it")
        void aGlobalCrossesToASiblingRuleDeclaredAfterwards() {
            shell.execute("""
                    declare Person
                        name : String
                        age  : int
                    end
                    """);
            shell.execute("global java.util.List auditLog");
            shell.execute("""
                    rule "audit"
                    when
                        $p : Person()
                    then
                        auditLog.add($p);
                    end
                    """);

            shell.ruleBase().session().setGlobal("auditLog", new java.util.ArrayList<>());
            shell.execute("/insert Person(name = \"Ann\", age = 30)");
            Outcome fired = shell.execute("/fire").orElseThrow();

            assertThat(fired).isInstanceOfSatisfying(Outcome.RulesFired.class,
                    f -> assertThat(f.total()).isEqualTo(1));
            assertThat(((java.util.List<?>) shell.ruleBase().session().getGlobal("auditLog"))).hasSize(1);
        }

        @Test
        @DisplayName("a query is invalidated exactly as a rule is")
        void aGlobalCrossesToASiblingQueryAndTheInvalidationIsReported() {
            shell.execute("declare Person name : String end");
            shell.execute("query \"everyone\"() $p : Person() end");

            Outcome result = shell.execute("global java.util.List auditLog").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.GlobalDeclared.class,
                    declared -> assertThat(declared.queriesInvalidated()).isEqualTo(1));
        }

        @Test
        @DisplayName("redefining a global under the same name, same type, reports "
                + "GlobalRedeclared naming the superseded snippet")
        void redefiningAGlobalReportsGlobalRedeclared() {
            Outcome.GlobalDeclared first =
                    (Outcome.GlobalDeclared) shell.execute("global java.util.List auditLog").orElseThrow();

            Outcome second = shell.execute("global java.util.List auditLog").orElseThrow();

            assertThat(second).isInstanceOfSatisfying(Outcome.GlobalRedeclared.class, redeclared -> {
                assertThat(redeclared.previousSnippetId()).isEqualTo(first.snippetId());
                assertThat(redeclared.snippetId()).isNotEqualTo(first.snippetId());
            });
        }

        @Test
        @DisplayName("unlike an import, a global can be redefined to a "
                + "genuinely different type, with nothing depending on it")
        void aGlobalWithNothingDependingOnItCanChangeType() {
            shell.execute("global java.util.List auditLog");

            Outcome result = shell.execute("global java.lang.String auditLog").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.GlobalRedeclared.class,
                    redeclared -> assertThat(redeclared.declaredType()).isEqualTo("java.lang.String"));
        }

        @Test
        @DisplayName("redefining a global to a type that breaks a dependent rule is Rejected, "
                + "and nothing changed - not the global, not the rule, not working memory")
        void redefiningToAnIncompatibleTypeIsRejectedAndNothingChanges() {
            shell.execute("""
                    declare Person
                        name : String
                        age  : int
                    end
                    """);
            shell.execute("global java.util.List auditLog");
            Outcome.Defined rule = (Outcome.Defined) shell.execute("""
                    rule "audit"
                    when
                        $p : Person()
                    then
                        auditLog.add($p);
                    end
                    """).orElseThrow();
            shell.execute("/insert Person(name = \"Ann\", age = 30)");

            Outcome result = shell.execute("global java.lang.String auditLog").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.Rejected.class,
                    rejected -> assertThat(rejected.diagnostics()).singleElement().satisfies(d ->
                            // Attributable via the engine's own mapped diagnostic, not by
                            // naming "auditLog" literally: the probe rejects because the
                            // REWRITTEN "audit" resource fails to compile under the new type,
                            // and the engine's own message for that names the incompatible
                            // usage and the new type instead - "The method add(Person) is
                            // undefined for the type String".
                            assertThat(d.message()).contains("String").contains("add")));
            assertThat(shell.ruleBase().session().getFactCount()).isEqualTo(1);
            assertThat(shell.ruleBase().session().getKieBase().getKiePackage("shell").getGlobalVariables())
                    .as("still the old List type")
                    .anySatisfy(g -> assertThat(g.toString()).contains("java.util.List"));
            // The rule's own resource is unchanged - still installed under its original id.
            assertThat(shell.execute("/list rules").orElseThrow())
                    .isInstanceOfSatisfying(Outcome.SnippetsListed.class, listed ->
                            assertThat(listed.snippets()).extracting(Outcome.SnippetSummary::id)
                                    .containsExactly(rule.snippetId()));
        }

        @Test
        @DisplayName("a malformed global statement is rejected with a located diagnostic, "
                + "never an uncaught exception")
        void aMalformedGlobalIsRejected() {
            Outcome result = shell.execute("global auditLog").orElseThrow();

            assertThat(result).isInstanceOf(Outcome.Rejected.class);
        }

        @Test
        @DisplayName("/global assigns and confirms with the "
                + "value's own rendering")
        void assigningAGlobalReportsGlobalAssigned() {
            shell.execute("global java.util.List auditLog");

            Outcome result = shell.execute("/global auditLog = new java.util.ArrayList()").orElseThrow();

            assertThat(result).isEqualTo(new Outcome.GlobalAssigned("auditLog", "[]"));
        }

        @Test
        @DisplayName("/global against an undeclared name is Rejected, attributably (measured "
                + "engine shape: 'Unexpected global')")
        void assigningAnUndeclaredGlobalIsRejected() {
            Outcome result = shell.execute("/global auditLog = new java.util.ArrayList()").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.Rejected.class, rejected ->
                    assertThat(rejected.diagnostics()).singleElement().satisfies(d ->
                            assertThat(d.message()).contains("auditLog")));
        }

        @Test
        @DisplayName("/global with a wrong-typed value is Rejected, attributably (measured "
                + "engine shape: 'Illegal class for global')")
        void assigningAWrongTypedValueIsRejected() {
            shell.execute("global java.util.List auditLog");

            Outcome result = shell.execute("/global auditLog = \"not a list\"").orElseThrow();

            assertThat(result).isInstanceOf(Outcome.Rejected.class);
        }

        @Test
        @DisplayName("/globals shows a declared-but-unassigned "
                + "global's null value")
        void globalsShowsAnUnassignedGlobalAsNull() {
            shell.execute("global java.util.List auditLog");

            Outcome result = shell.execute("/globals").orElseThrow();

            assertThat(result).isEqualTo(new Outcome.GlobalsListed(
                    List.of(new Outcome.GlobalRow("auditLog", "java.util.List", "null"))));
        }

        @Test
        @DisplayName("/globals shows an assigned global's real value after /global")
        void globalsShowsAnAssignedGlobalsRealValue() {
            shell.execute("global java.util.List auditLog");
            shell.execute("/global auditLog = new java.util.ArrayList()");

            Outcome result = shell.execute("/globals").orElseThrow();

            assertThat(result).isEqualTo(new Outcome.GlobalsListed(
                    List.of(new Outcome.GlobalRow("auditLog", "java.util.List", "[]"))));
        }

        @Test
        @DisplayName("declaring a global rewrites an active agenda-group rule's own resource, which routes through "
                + "RuleBase.installCarryingAgendaGroup and replaces the live session exactly as a fresh rule submission "
                + "does. It must remap the fact-handle registry the same way, or every live handle goes stale silently "
                + "- null to every read, and /delete --all reports zero retracted - while the fact itself is still live "
                + "under a new handle and fires normally")
        void declaringAGlobalBesideAnAgendaGroupRuleRemapsLiveHandles() {
            shell.execute("""
                    declare Person
                        name : String
                    end
                    """);
            shell.execute("""
                    rule "grouped"
                        agenda-group "phase1"
                    when
                        $p : Person()
                    then
                    end
                    """);
            Outcome.Inserted inserted =
                    (Outcome.Inserted) shell.execute("/insert Person(name = \"Ann\")").orElseThrow();
            int handleId = inserted.handleId();

            Outcome declared = shell.execute("global java.util.List auditLog").orElseThrow();
            // The rewrite carries the identical cost the rule-submission path reports - a session
            // replacement re-arms the agenda - so it must be visible here too, wrapped in the same
            // Outcome.WorkingMemoryRefreshed submitRule already uses, not silently absorbed into a plain
            // GlobalDeclared.
            assertThat(declared).isInstanceOfSatisfying(Outcome.WorkingMemoryRefreshed.class, refreshed -> {
                assertThat(refreshed.refiredEligibleCount()).isEqualTo(1);
                assertThat(refreshed.inner()).isInstanceOfSatisfying(Outcome.GlobalDeclared.class,
                        g -> assertThat(g.rulesInvalidated()).isEqualTo(1));
            });

            // The fact is still live - findable by the very id /insert handed out, not a ghost
            // /delete can "retract" without touching anything real.
            Outcome facts = shell.execute("/facts").orElseThrow();
            assertThat(facts).isInstanceOfSatisfying(Outcome.FactsListed.class,
                    listed -> assertThat(listed.rows()).extracting(Outcome.FactRow::handleId)
                            .containsExactly(handleId));

            Outcome deleted = shell.execute("/delete $" + handleId).orElseThrow();
            assertThat(deleted).isInstanceOf(Outcome.Retracted.class);

            Outcome afterDelete = shell.execute("/facts").orElseThrow();
            assertThat(afterDelete).isInstanceOfSatisfying(Outcome.FactsListed.class,
                    listed -> assertThat(listed.rows()).isEmpty());

            // The engine's own session-truth agrees with the shell now - no ghost left for
            // /fire to match against.
            Outcome fired = shell.execute("/fire --agenda-group phase1").orElseThrow();
            assertThat(fired).isInstanceOfSatisfying(Outcome.AgendaGroupFired.class,
                    f -> assertThat(f.total()).isZero());
        }

        @Test
        @DisplayName("dropping a global rewrites an active agenda-group rule's own resource exactly as declaring one does "
                + "using the same remap machinery - but until now dropGlobal never reported the cost, so the re-armed "
                + "agenda was incurred silently instead of reported through Outcome.WorkingMemoryRefreshed")
        void droppingAGlobalBesideAnAgendaGroupRuleReportsTheRefresh() {
            shell.execute("""
                    declare Person
                        name : String
                    end
                    """);
            shell.execute("global java.util.List otherGlobal");
            shell.execute("""
                    rule "grouped"
                        agenda-group "phase1"
                    when
                        $p : Person()
                    then
                    end
                    """);
            Outcome.Inserted inserted =
                    (Outcome.Inserted) shell.execute("/insert Person(name = \"Ann\")").orElseThrow();
            int handleId = inserted.handleId();
            shell.execute("/fire --agenda-group phase1");

            Outcome dropped = shell.execute("/drop global otherGlobal").orElseThrow();

            assertThat(dropped).isInstanceOfSatisfying(Outcome.WorkingMemoryRefreshed.class, refreshed -> {
                assertThat(refreshed.refiredEligibleCount())
                        .as("the one live fact was carried across the session replacement "
                                + "dropGlobal's own rewrite triggered - this cost must be "
                                + "reported, not silently incurred")
                        .isEqualTo(1);
                assertThat(refreshed.inner()).isInstanceOf(Outcome.Dropped.class);
            });
            // The fact is still live under its original id - proof the handle was remapped,
            // not merely that Outcome.WorkingMemoryRefreshed's own count was reported honestly.
            Outcome facts = shell.execute("/facts").orElseThrow();
            assertThat(facts).isInstanceOfSatisfying(Outcome.FactsListed.class,
                    listed -> assertThat(listed.rows()).extracting(Outcome.FactRow::handleId)
                            .containsExactly(handleId));
        }
    }

    @Nested
    @DisplayName("/set")
    class Settings {

        @Test
        @DisplayName("a fresh session's /set lists table.max-width "
                + "at its default")
        void freshSessionListsTheDefault() {
            Outcome result = shell.execute("/set").orElseThrow();

            assertThat(result).isEqualTo(new Outcome.SettingsListed(List.of(
                    new Outcome.SettingRow("table.max-width", "80", "80"),
                    new Outcome.SettingRow("package", "rules", "rules"),
                    new Outcome.SettingRow("fire.stack-trace", "false", "false"),
                    new Outcome.SettingRow("ask", "remote", "remote"),
                    new Outcome.SettingRow("wait", "", "")))); // M24 T-3
        }

        @Test
        @DisplayName("/set table.max-width 120 confirms, and takes effect immediately - provable "
                + "only by a second /set inside the same session, not by inspecting internals")
        void changingASettingTakesEffectImmediately() {
            Outcome changed = shell.execute("/set table.max-width 120").orElseThrow();
            assertThat(changed).isEqualTo(new Outcome.SettingChanged("table.max-width", "120"));

            Outcome listed = shell.execute("/set").orElseThrow();
            assertThat(listed).isEqualTo(new Outcome.SettingsListed(List.of(
                    new Outcome.SettingRow("table.max-width", "120", "80"),
                    new Outcome.SettingRow("package", "rules", "rules"),
                    new Outcome.SettingRow("fire.stack-trace", "false", "false"),
                    new Outcome.SettingRow("ask", "remote", "remote"),
                    new Outcome.SettingRow("wait", "", "")))); // M24 T-3
        }

        @Test
        @DisplayName("the story's own third scenario: a changed setting survives /reset, "
                + "a global does not")
        void settingsSurviveAResetWhileAGlobalDoesNot() {
            shell.execute("global java.util.List auditLog");
            shell.execute("/set table.max-width 120");

            shell.execute("/reset");

            assertThat(shell.execute("/globals").orElseThrow())
                    .as("the global is gone with the rest of the rule base")
                    .isEqualTo(new Outcome.GlobalsListed(List.of()));
            assertThat(shell.execute("/set").orElseThrow()).isEqualTo(new Outcome.SettingsListed(List.of(
                    new Outcome.SettingRow("table.max-width", "120", "80"),
                    new Outcome.SettingRow("package", "rules", "rules"),
                    new Outcome.SettingRow("fire.stack-trace", "false", "false"),
                    new Outcome.SettingRow("ask", "remote", "remote"),
                    new Outcome.SettingRow("wait", "", "")))); // M24 T-3
        }

        @Test
        @DisplayName("naming a setting that does not exist is refused, listing the settings that do")
        void unknownSettingIsRefused() {
            Outcome result = shell.execute("/set bogus 1").orElseThrow();

            assertThat(result).isEqualTo(new Outcome.UnknownSetting("bogus",
                    List.of("table.max-width", "package", "fire.stack-trace", "ask", "wait"))); // M24 T-3
        }

        @Test
        @DisplayName("a non-numeric table.max-width is refused with nothing changed, "
                + "the same NoOp shape ResetCommand/ClasspathCommand use for a malformed argument")
        void nonNumericValueIsRefusedAndNothingChanges() {
            Outcome result = shell.execute("/set table.max-width notanumber").orElseThrow();

            assertThat(result).isInstanceOf(Outcome.NoOp.class);
            assertThat(shell.execute("/set").orElseThrow()).isEqualTo(new Outcome.SettingsListed(List.of(
                    new Outcome.SettingRow("table.max-width", "80", "80"),
                    new Outcome.SettingRow("package", "rules", "rules"),
                    new Outcome.SettingRow("fire.stack-trace", "false", "false"),
                    new Outcome.SettingRow("ask", "remote", "remote"),
                    new Outcome.SettingRow("wait", "", "")))); // M24 T-3
        }

        @Test
        @DisplayName("table.max-width below a usable minimum is refused, "
                + "the same NoOp shape a non-numeric value already gets - zero and negative "
                + "values used to be accepted and silently disabled truncation entirely")
        void tooSmallTableMaxWidthIsRefusedAndNothingChanges() {
            Outcome zero = shell.execute("/set table.max-width 0").orElseThrow();
            assertThat(zero).isInstanceOf(Outcome.NoOp.class);

            Outcome negative = shell.execute("/set table.max-width -20").orElseThrow();
            assertThat(negative).isInstanceOf(Outcome.NoOp.class);

            assertThat(shell.execute("/set").orElseThrow()).isEqualTo(new Outcome.SettingsListed(List.of(
                    new Outcome.SettingRow("table.max-width", "80", "80"),
                    new Outcome.SettingRow("package", "rules", "rules"),
                    new Outcome.SettingRow("fire.stack-trace", "false", "false"),
                    new Outcome.SettingRow("ask", "remote", "remote"),
                    new Outcome.SettingRow("wait", "", "")))); // M24 T-3
        }

        @Test
        @DisplayName("/set with a name but no value is refused, nothing changed")
        void missingValueIsRefused() {
            Outcome result = shell.execute("/set table.max-width").orElseThrow();

            assertThat(result).isInstanceOf(Outcome.NoOp.class);
        }

        @Test
        @DisplayName("/set package changes what Shell.packageName() reads through, "
                + "reachable by SaveCommand on the very next /save")
        void setPackageChangesThePackageNameReadThrough() {
            assertThat(shell.packageName()).isEqualTo("rules");

            Outcome changed = shell.execute("/set package com.acme").orElseThrow();

            assertThat(changed).isEqualTo(new Outcome.SettingChanged("package", "com.acme"));
            assertThat(shell.packageName()).isEqualTo("com.acme");
        }

        @Test
        @DisplayName("/set fire.stack-trace true/false changes what "
                + "Shell.stackTraceOnRequest() reads through")
        void setFireStackTraceChangesTheFlagReadThrough() {
            assertThat(shell.stackTraceOnRequest()).isFalse();

            Outcome changed = shell.execute("/set fire.stack-trace true").orElseThrow();

            assertThat(changed).isEqualTo(new Outcome.SettingChanged("fire.stack-trace", "true"));
            assertThat(shell.stackTraceOnRequest()).isTrue();

            shell.execute("/set fire.stack-trace false");
            assertThat(shell.stackTraceOnRequest()).isFalse();
        }

        @Test
        @DisplayName("a fire.stack-trace value that is not 'true'/'false' is refused, "
                + "nothing changed, the same NoOp shape a bad table.max-width uses")
        void nonBooleanStackTraceValueIsRefusedAndNothingChanges() {
            Outcome result = shell.execute("/set fire.stack-trace maybe").orElseThrow();

            assertThat(result).isInstanceOf(Outcome.NoOp.class);
            assertThat(shell.stackTraceOnRequest()).isFalse();
        }
    }

    @Nested
    @DisplayName("the bare-expression suggestion")
    class BareExpression {

        @Test
        @DisplayName("bare input reports NotADefinition, "
                + "suggesting /eval with the exact same text")
        void bareInputSuggestsEval() {
            Outcome result = shell.execute("2 + 2").orElseThrow();

            assertThat(result).isEqualTo(new Outcome.NotADefinition("2 + 2"));
        }

        @Test
        @DisplayName("the suggestion is never suppressed by --quiet")
        void theSuggestionIsNeverSuppressedByQuiet() {
            Outcome result = shell.execute("2 + 2").orElseThrow();

            TextRenderer.Options quiet = new TextRenderer.Options(false, true, TextRenderer.DEFAULT_TABLE_WIDTH);
            assertThat(TextRenderer.render(result, quiet)).isPresent();
        }
    }

    @Nested
    @DisplayName("disableConfirmations() - the non-interactive answer to a pending confirmation")
    class DisableConfirmations {

        @Test
        @DisplayName("a /save that would ask to overwrite is "
                + "refused outright, and the file on disk is untouched")
        void saveConfirmationIsRefusedOutright(@TempDir Path tempDir) throws IOException {
            Path target = tempDir.resolve("existing.drl");
            Files.writeString(target, "original content");
            shell.disableConfirmations();

            Optional<Outcome> result = shell.execute("/save " + target);

            assertThat(result.orElseThrow()).isInstanceOfSatisfying(
                    Outcome.NonInteractiveConfirmationRefused.class,
                    refused -> assertThat(refused.question()).contains(target.toString()));
            assertThat(Files.readString(target)).isEqualTo("original content");
            assertThat(shell.isPending()).as("nothing left pending to consume the next line").isFalse();
        }

        @Test
        @DisplayName("a /drop needing confirmation is refused the same way, proven "
                + "independently of /save")
        void dropConfirmationIsRefusedOutright() {
            shell.execute("declare Person\n    age : int\nend");
            shell.execute("/insert Person(age = 30)");
            shell.disableConfirmations();

            Optional<Outcome> result = shell.execute("/drop 1");

            assertThat(result.orElseThrow()).isInstanceOf(Outcome.NonInteractiveConfirmationRefused.class);
            assertThat(shell.ruleBase().session().getFactCount()).isEqualTo(1);
            assertThat(shell.ruleBase().factType("Person").orElse(null)).isNotNull();
        }

        @Test
        @DisplayName("without disableConfirmations(), interactive behavior is unchanged: "
                + "the confirmation still resolves on the next typed line")
        void interactiveBehaviorIsUnchanged(@TempDir Path tempDir) throws IOException {
            Path target = tempDir.resolve("existing.drl");
            Files.writeString(target, "original content");

            Optional<Outcome> asked = shell.execute("/save " + target);
            assertThat(asked.orElseThrow()).isInstanceOf(Outcome.OverwriteConfirmationRequired.class);

            Optional<Outcome> answered = shell.execute("yes");
            assertThat(answered.orElseThrow()).isInstanceOf(Outcome.Saved.class);
        }
    }

    @Nested
    @DisplayName("Shell.execute records one history entry per complete unit")
    class HistoryRecording {

        @Test
        @DisplayName("a three-line snippet fed as three separate "
                + "execute calls records exactly one entry, the whole joined text")
        void multiLineSnippetRecordsAsOneEntry() {
            shell.execute("declare Person");
            shell.execute("    age : int");
            shell.execute("end");

            assertThat(shell.historyEntries()).hasSize(1);
            assertThat(shell.historyEntries().getFirst().text())
                    .isEqualTo("declare Person\n    age : int\nend");
        }

        @Test
        @DisplayName("a single-line command records one entry")
        void singleLineCommandRecordsOneEntry() {
            shell.execute("/list");

            assertThat(shell.historyEntries()).extracting(HistoryStore.Entry::text)
                    .containsExactly("/list");
        }

        @Test
        @DisplayName("a rejected multi-line snippet is still recorded - \"including rejected "
                + "snippets,\" the story's own wording")
        void aRejectedSnippetIsStillRecorded() {
            shell.execute("rule \"bad\"");
            shell.execute("when Ghost()");
            shell.execute("then end");

            assertThat(shell.historyEntries()).hasSize(1);
            assertThat(shell.historyEntries().getFirst().text()).contains("Ghost()");
        }

        @Test
        @DisplayName("bare, non-definition input is recorded too")
        void bareInputIsRecorded() {
            shell.execute("2 + 2");

            assertThat(shell.historyEntries()).extracting(HistoryStore.Entry::text)
                    .containsExactly("2 + 2");
        }

        @Test
        @DisplayName("/cancel, typed explicitly while nothing is pending, records nothing")
        void cancelWithNothingPendingRecordsNothing() {
            shell.execute("/cancel");

            assertThat(shell.historyEntries()).isEmpty();
        }

        @Test
        @DisplayName("/cancel abandoning a pending snippet records what was typed, so it can be "
                + "recalled, fixed and resubmitted rather than retyped from scratch")
        void cancelAbandoningASnippetRecordsWhatWasTyped() {
            shell.execute("rule \"x\"");
            shell.execute("/cancel");

            assertThat(shell.historyEntries()).extracting(HistoryStore.Entry::text).containsExactly("rule \"x\"");
        }

        @Test
        @DisplayName("answering a pending confirmation records nothing")
        void confirmationAnswerRecordsNothing(@TempDir Path tempDir) throws IOException {
            Path target = tempDir.resolve("existing.drl");
            Files.writeString(target, "original content");
            shell.execute("/save " + target);
            int beforeAnswer = shell.historyEntries().size();

            shell.execute("yes");

            assertThat(shell.historyEntries()).hasSize(beforeAnswer);
        }

        @Test
        @DisplayName("/cancel with nothing pending answers silently and records nothing")
        void cancelWithNothingPendingIsSilent() {
            Optional<Outcome> result = shell.execute("/cancel");

            assertThat(result).isEmpty();
            assertThat(shell.historyEntries()).isEmpty();
        }

        @Test
        @DisplayName("a failed command still lands in history")
        void aFailedCommandStillLandsInHistory() {
            shell.execute("/nonexistentcommand");

            assertThat(shell.historyEntries()).extracting(HistoryStore.Entry::text)
                    .containsExactly("/nonexistentcommand");
        }

        @Test
        @DisplayName("/cancel abandoning a watch block records every line typed into it")
        void cancelAbandoningAWatchBlockRecordsWhatWasTyped() {
            dev.kierat.drlshell.spi.Engine engine = new dev.kierat.drlshell.spi.Engine() {
                @Override public boolean supports(dev.kierat.drlshell.spi.Primitive primitive) {
                    return true;
                }
            };
            try (Shell attached = new Shell(new ShellContext(), engine)) {
                attached.execute("/watch --wait 5s");
                attached.execute("/facts --after=fire");
                attached.execute("/cancel");

                assertThat(attached.historyEntries()).extracting(HistoryStore.Entry::text)
                        .containsExactly("/watch --wait 5s", "/facts --after=fire", "/cancel");
            }
        }
    }

    @Nested
    @DisplayName("/history and /!")
    class HistoryAndBang {

        @Test
        @DisplayName("/history lists a recorded entry with its "
                + "sequence number and headline")
        void historyListsARecordedEntry() {
            shell.execute("declare Person\n    age : int\nend");

            Outcome outcome = shell.execute("/history").orElseThrow();

            assertThat(outcome).isInstanceOfSatisfying(Outcome.HistoryListed.class, listed -> {
                assertThat(listed.entries()).hasSize(2);
                assertThat(listed.entries().get(0).sequenceNumber()).isEqualTo(1);
                assertThat(listed.entries().get(0).headline()).isEqualTo("declare Person");
            });
        }

        @Test
        @DisplayName("/! N re-submits entry N as if typed, producing the identical Outcome a "
                + "fresh submission would")
        void bangReSubmitsAsIfTyped() {
            shell.execute("declare Person\n    age : int\nend");

            Outcome replayed = shell.execute("/! 1").orElseThrow();

            assertThat(replayed).isInstanceOfSatisfying(Outcome.TypeRedefined.class,
                    redefined -> assertThat(redefined.name()).isEqualTo("Person"));
        }

        @Test
        @DisplayName("/history --rerun N is the identical operation as /! N")
        void rerunFlagIsIdenticalToBang() {
            shell.execute("declare Person\n    age : int\nend");

            Outcome replayed = shell.execute("/history --rerun 1").orElseThrow();

            assertThat(replayed).isInstanceOfSatisfying(Outcome.TypeRedefined.class,
                    redefined -> assertThat(redefined.name()).isEqualTo("Person"));
        }

        @Test
        @DisplayName("replaying itself becomes a new history entry, exactly as retyping would "
                + "- both the '/! 1' line itself, and the text it replayed")
        void replayingBecomesANewEntry() {
            shell.execute("/list");

            shell.execute("/! 1");

            assertThat(shell.historyEntries()).extracting(HistoryStore.Entry::text)
                    .containsExactly("/list", "/! 1", "/list");
        }

        @Test
        @DisplayName("an out-of-range sequence number is a located NoOp, never a thrown exception")
        void outOfRangeSequenceNumberIsALocatedNoOp() {
            Outcome outcome = shell.execute("/! 99").orElseThrow();

            assertThat(outcome).isInstanceOfSatisfying(Outcome.NoOp.class,
                    noOp -> assertThat(noOp.explanation()).contains("99"));
        }

        @Test
        @DisplayName("a non-numeric sequence number is a located NoOp, never a thrown exception")
        void nonNumericSequenceNumberIsALocatedNoOp() {
            Outcome outcome = shell.execute("/! abc").orElseThrow();

            assertThat(outcome).isInstanceOfSatisfying(Outcome.NoOp.class,
                    noOp -> assertThat(noOp.explanation()).contains("abc"));
        }
    }

    @Nested
    @DisplayName("\"pending work is visible\"")
    class PendingWork {

        @Test
        @DisplayName("false on a fresh session")
        void falseOnAFreshSession() {
            assertThat(shell.hasPendingWork()).isFalse();
        }

        @Test
        @DisplayName("true after an insert, false again after an unbounded /fire consumes it")
        void trueAfterInsertFalseAfterUnboundedFire() {
            shell.execute("declare Person\n    age : int\nend");
            shell.execute("rule \"adult\" when $p : Person(age >= 18) then end");

            shell.execute("/insert Person(age = 30)");
            assertThat(shell.hasPendingWork()).isTrue();

            shell.execute("/fire");
            assertThat(shell.hasPendingWork()).isFalse();
        }

        @Test
        @DisplayName("still true after a bounded /fire whose limit was reached")
        void stillTrueAfterABoundedFireThatHitItsLimit() {
            shell.execute("declare Person\n    age : int\nend");
            shell.execute("rule \"r1\" when $p : Person(age >= 0) then end");
            shell.execute("rule \"r2\" when $p : Person(age >= 0) then end");

            shell.execute("/insert Person(age = 30)");
            shell.execute("/fire 1");

            assertThat(shell.hasPendingWork())
                    .as("one of the two matching activations was left unfired")
                    .isTrue();
        }

        @Test
        @DisplayName("/delete --all <pattern> never clears the flag - it "
                + "retracts only what matched, so an unrelated fact's own still-pending "
                + "activation must not be reported as settled")
        void deleteAllByPatternNeverClearsTheFlag() {
            shell.execute("declare Person\n    age : int\nend");
            shell.execute("declare Order\n    id : int\nend");
            shell.execute("rule \"r\" when $o : Order() then end");
            shell.execute("/insert Person(age = 30)");
            shell.execute("/insert Order(id = 7)");
            assertThat(shell.hasPendingWork()).isTrue();
            // The /agenda call that used to stand here was a workaround, not a step this scenario
            // needs: without it, /delete --all <pattern> crashed with a raw NullPointerException
            // out of drools-core, which was named and left open once. It is the unremovable-query
            // constraint, closed by RuleBase.flushPropagation - so the workaround is gone and this
            // test asserts that subject directly, as it always meant to.
            Outcome deleted = shell.execute("/delete --all Person()").orElseThrow();

            assertThat(deleted).isEqualTo(new Outcome.AllRetracted(1, false));
            assertThat(shell.hasPendingWork())
                    .as("Order's own activation was never touched - still genuinely pending")
                    .isTrue();
        }

        @Test
        @DisplayName("bare /delete --all still clears the flag - working "
                + "memory really is empty afterward")
        void bareDeleteAllStillClearsTheFlag() {
            shell.execute("declare Person\n    age : int\nend");
            shell.execute("/insert Person(age = 30)");
            assertThat(shell.hasPendingWork()).isTrue();

            Outcome deleted = shell.execute("/delete --all").orElseThrow();

            assertThat(deleted).isEqualTo(new Outcome.AllRetracted(1, true));
            assertThat(shell.hasPendingWork()).isFalse();
        }

        @Test
        @DisplayName("/reset and /reset --facts both clear the flag")
        void resetClearsTheFlag() {
            shell.execute("declare Person\n    age : int\nend");
            shell.execute("/insert Person(age = 30)");
            assertThat(shell.hasPendingWork()).isTrue();

            shell.execute("/reset");
            assertThat(shell.hasPendingWork()).isFalse();

            shell.execute("declare Person\n    age : int\nend");
            shell.execute("/insert Person(age = 30)");
            assertThat(shell.hasPendingWork()).isTrue();

            shell.execute("/reset --facts");
            assertThat(shell.hasPendingWork()).isFalse();
        }

        @Test
        @DisplayName("a session replacement that re-arms the agenda "
                + "(Outcome.WorkingMemoryRefreshed) makes the flag true again, even "
                + "though the fact that triggered it was fully fired over before the swap")
        void sessionRefreshedMakesTheFlagTrueAgain() {
            shell.execute("declare Person\n    age : int\nend");
            shell.execute("/insert Person(age = 30)");
            shell.execute("/fire");
            assertThat(shell.hasPendingWork()).as("fully fired, nothing pending").isFalse();

            // A brand-new agenda-group rule, installed with the fact already live, swaps the
            // session and carries the fact over, eligible to match and fire again
            // - Outcome.WorkingMemoryRefreshed wraps the ordinary Defined this reports.
            Optional<Outcome> result = shell.execute("""
                    rule "grouped"
                        agenda-group "phase1"
                    when
                        $p : Person(age >= 18)
                    then
                    end
                    """);
            assertThat(result.orElseThrow()).isInstanceOf(Outcome.WorkingMemoryRefreshed.class);

            assertThat(shell.hasPendingWork())
                    .as("the carried-over fact is eligible to fire again - real work is pending")
                    .isTrue();
        }

        @Test
        @DisplayName("a grouped fire leaves the flag alone - it never drains "
                + "the whole agenda, so it can never conclude that nothing is pending")
        void aGroupedFireLeavesTheFlagAlone() {
            shell.execute("declare Person\n    age : int\nend");
            shell.execute("rule \"g\"\n    agenda-group \"phase1\"\nwhen\n    $p : Person()\nthen\nend");
            shell.execute("/insert Person(age = 30)");
            assertThat(shell.hasPendingWork()).isTrue();

            Outcome fired = shell.execute("/fire --agenda-group phase1").orElseThrow();

            assertThat(fired).isInstanceOf(Outcome.AgendaGroupFired.class);
            assertThat(shell.hasPendingWork())
                    .as("over-reporting a hint is the safe direction, and the opposite of the earlier "
                            + "own under-reporting defect - stated in updatePendingFlag, not "
                            + "left to default")
                    .isTrue();
        }

        @Test
        @DisplayName("a bare rule/query definition alone leaves the flag unchanged - the accepted, documented residual gap")
        void aBareDefinitionAloneLeavesTheFlagUnchanged() {
            shell.execute("declare Person\n    age : int\nend");

            assertThat(shell.hasPendingWork()).isFalse();
            shell.execute("rule \"adult\" when $p : Person(age >= 18) then end");
            assertThat(shell.hasPendingWork()).isFalse();
        }
    }

    @Nested
    @DisplayName("a name is scoped to its own DRL namespace, so one kind "
            + "never supersedes another that merely shares its name")
    class CrossKindNames {

        /**
         * The engine's own namespace partition, measured across all ten kind pairs, is pinned by
         * {@code CrossKindNameContractTest}: only {@code RULE}/{@code QUERY} genuinely collide.
         * These four cases are the shell-level consequence - every pair used to collide, because
         * {@code SnippetStore.activeByName} was kind-agnostic.
         */
        @Test
        @DisplayName("a rule named like a declared type leaves the type alone - and its facts readable")
        void aRuleDoesNotSupersedeADeclaredType() {
            shell.execute("declare Person\n    age : int\nend");
            shell.execute("declare Order\n    id : int\nend");
            shell.execute("/insert Person(age = 30)");

            Outcome defined = shell.execute("rule \"Person\" when $o : Order() then end").orElseThrow();

            assertThat(defined)
                    .as("a brand new rule, not a replacement of the type that shares its name")
                    .isInstanceOf(Outcome.Defined.class);
            assertThat(shell.ruleBase().factType("Person").orElse(null))
                    .as("the declared type must still exist")
                    .isNotNull();
            assertThat(shell.execute("/facts $1").orElseThrow())
                    .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories
                            .type(Outcome.FactInspected.class))
                    .satisfies(inspected -> assertThat(inspected.fields())
                            .as("destroying the type would leave its live fact's fields unreadable")
                            .isNotEmpty());
        }

        @Test
        @DisplayName("a query named like a declared type leaves the type alone")
        void aQueryDoesNotSupersedeADeclaredType() {
            shell.execute("declare Person\n    age : int\nend");
            shell.execute("declare Order\n    id : int\nend");

            Outcome defined = shell.execute("query \"Person\" $o : Order() end").orElseThrow();

            assertThat(defined).isInstanceOf(Outcome.Defined.class);
            assertThat(shell.ruleBase().factType("Person").orElse(null)).isNotNull();
        }

        @Test
        @DisplayName("a function still supersedes a declared type of the same name - the second "
                + "pair the engine itself refuses to let coexist")
        void aFunctionStillSupersedesADeclaredType() {
            shell.execute("declare Person\n    age : int\nend");

            Outcome replaced = shell.execute("function int Person(int x) { return x; }").orElseThrow();

            assertThat(replaced)
                    .as("a DRL function's holder class takes the type's own name, so the engine "
                            + "refuses coexistence - this must stay a replacement")
                    .isInstanceOf(Outcome.Replaced.class);
        }

        @Test
        @DisplayName("a declared type named like an existing rule leaves the rule alone")
        void aDeclaredTypeDoesNotSupersedeARule() {
            shell.execute("declare Order\n    id : int\nend");
            shell.execute("rule \"Thing\" when $o : Order() then end");

            Outcome defined = shell.execute("declare Thing\n    n : int\nend").orElseThrow();

            assertThat(defined).isInstanceOf(Outcome.Defined.class);
            assertThat(shell.ruleBase().hasRule("Thing"))
                    .as("the rule must survive a type declaration that shares its name")
                    .isTrue();
        }

        @Test
        @DisplayName("a query still supersedes a rule of the same name - the one pair the engine "
                + "itself refuses to let coexist")
        void aQueryStillSupersedesARuleOfTheSameName() {
            shell.execute("declare Order\n    id : int\nend");
            shell.execute("rule \"both\" when $o : Order() then end");

            Outcome replaced = shell.execute("query \"both\" $o : Order() end").orElseThrow();

            assertThat(replaced)
                    .as("rule and query share one DRL namespace - this must stay a replacement")
                    .isInstanceOf(Outcome.Replaced.class);
        }

        @Test
        @DisplayName("/drop <kind> <name> reaches the right one of two same-named snippets")
        void dropResolvesWithinTheRequestedKindsNamespace() {
            shell.execute("declare Order\n    id : int\nend");
            shell.execute("declare Person\n    age : int\nend");
            shell.execute("rule \"Person\" when $o : Order() then end");

            Outcome dropped = shell.execute("/drop rule \"Person\"").orElseThrow();

            assertThat(dropped)
                    .as("DropCommand looked the name up kind-agnostically and then filtered by "
                            + "kind, so it answered with the declared type and reported "
                            + "'no such snippet' for a rule that genuinely exists")
                    .isInstanceOf(Outcome.Dropped.class);
            assertThat(shell.ruleBase().factType("Person").orElse(null))
                    .as("and the type it shares a name with is untouched")
                    .isNotNull();
        }
    }

    @Nested
    @DisplayName("a query resource is never installed while inserts are un-propagated, so it can always be removed again")
    class PropagationFlush {

        /**
         * The engine-level constraint these four tests close at the {@code Shell} level is
         * pinned separately, against raw Drools, by {@code QueryResourceRemovalContractTest}.
         * Every one of them ends in {@code Outcome.InternalError} - {@code Shell.execute}'s own
         * backstop catching a raw {@code NullPointerException} out of {@code drools-core} -
         * before {@code RuleBase.flushPropagation} existed.
         */
        @Test
        @DisplayName("/delete --all <pattern> with an un-propagated sibling match - the reported transcript, without its "
                + "/agenda workaround")
        void deleteAllByPatternWithAnUnpropagatedSiblingMatch() {
            unpropagatedSessionWithASiblingRule();

            Outcome deleted = shell.execute("/delete --all Person(age < 100)").orElseThrow();

            assertThat(deleted).isEqualTo(new Outcome.AllRetracted(1, false));
        }

        @Test
        @DisplayName("/query <pattern> with an un-propagated sibling match - the ad-hoc query path, which the original "
                + "report never named")
        void adHocQueryWithAnUnpropagatedSiblingMatch() {
            unpropagatedSessionWithASiblingRule();

            Outcome queried = shell.execute("/query Person(age < 100)").orElseThrow();

            assertThat(queried).isInstanceOf(Outcome.QueryResult.class);
        }

        @Test
        @DisplayName("/drop query - a permanent named query added after an insert, reached by a completely different "
                + "command from every path originally named")
        void droppingANamedQueryAddedAfterAnInsert() {
            unpropagatedSessionWithASiblingRule();
            shell.execute("query \"q\" $p : Person() end");

            Outcome dropped = shell.execute("/drop query \"q\"").orElseThrow();

            assertThat(dropped).isInstanceOf(Outcome.Dropped.class);
        }

        @Test
        @DisplayName("declaring a global rewrites every active query resource - an ordinary "
                + "definition, and the fourth reach of the same crash")
        void declaringAGlobalWhileAnActiveQueryExists() {
            unpropagatedSessionWithASiblingRule();
            shell.execute("query \"q\" $p : Person() end");

            Outcome declared = shell.execute("global java.lang.String note").orElseThrow();

            assertThat(declared).isInstanceOf(Outcome.GlobalDeclared.class);
        }

        /**
         * One live {@code Person} that has never had Phreak's own lazy propagation forced, and
         * a sibling rule naming {@code Person} - which is what made the old priming
         * gate judge priming unsafe and skip it, leaving the session in exactly the state the
         * unremovable-query constraint needs.
         */
        private void unpropagatedSessionWithASiblingRule() {
            shell.execute("declare Person\n    age : int\nend");
            shell.execute("rule \"keep\" when $p : Person(age > 0) then end");
            shell.execute("/insert Person(age = 30)");
        }
    }


    @Nested
    @DisplayName("the engine throws while evaluating the author's own rule code")
    class RuntimeEvaluationFailures {

        /** A function every rule below calls: fine for any argument but 1, which divides by zero. */
        private static final String BOOM = "function int boom(int n) { return 1 / (n - 1); }";

        @Test
        @DisplayName("a rule whose constraint throws while it is promoted is rejected, and never goes live - and the rule "
                + "base is what proves it, not the Outcome")
        void aRuleWhoseConstraintThrowsIsRejectedAndNeverGoesLive() {
            sessionWithAThrowingFunctionAndAMatchingFact();

            Outcome result = shell.execute("""
                    rule "ghost"
                    when
                        Person(boom(age) > 0)
                    then
                        System.out.println("GHOST FIRED");
                    end
                    """).orElseThrow();

            assertThat(result)
                    .as("the author's own rule failing to evaluate is not an internal error")
                    .isInstanceOf(Outcome.Rejected.class);
            assertThat(rulesOverview().rules())
                    .as("a rejected snippet leaves the rule base exactly as it was - "
                            + "before this fix the rule was live, fired, and could be neither "
                            + "listed by /list, inspected by /rules <name>, dropped nor saved")
                    .isEmpty();
        }

        @Test
        @DisplayName("an ad-hoc /query whose constraint throws is reported, and leaves no transient query behind - the "
                + "temporary query is discarded")
        void anAdHocQueryWhoseConstraintThrowsLeavesNothingBehind() {
            sessionWithAThrowingFunctionAndAMatchingFact();

            Outcome result = shell.execute("/query Person(boom(age) > 0)").orElseThrow();

            assertThat(result.isFailure())
                    .as("reported as a failure of the pattern the author typed, not as "
                            + "\"this is a bug, please report it\"")
                    .isTrue();
            assertThat(rulesOverview().queryCount())
                    .as("the synthetic $adhoc$N resource is removed even when reading its "
                            + "results throws - before this fix it leaked into the rule base, "
                            + "was counted by /rules, and re-threw on every later command")
                    .isZero();
        }

        @Test
        @DisplayName("and the rejection names neither the transient query nor the file this "
                + "shell wrote for it - only the constraint the author typed")
        void anAdHocQueryFailureNamesNoScaffolding() {
            sessionWithAThrowingFunctionAndAMatchingFact();

            Outcome result = shell.execute("/query Person(boom(age) > 0)").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.Rejected.class,
                    rejected -> assertThat(rejected.diagnostics())
                            .extracting(Outcome.Diagnostic::message)
                            .allSatisfy(message -> assertThat(message)
                                    .as("$adhoc$3 and shell/adhoc-3.drl are this shell's own "
                                            + "scaffolding - the same boundary, applied to a second "
                                            + "kind of failure")
                                    .doesNotContain("$adhoc$")
                                    .doesNotContain(".drl")
                                    .contains("boom(age) > 0")));
        }

        @Test
        @DisplayName("a pattern-addressed command whose constraint throws is reported the "
                + "same way - /facts is the second caller of the same transient-query path")
        void aPatternAddressedCommandWhoseConstraintThrowsIsReported() {
            sessionWithAThrowingFunctionAndAMatchingFact();

            Outcome result = shell.execute("/facts Person(boom(age) > 0)").orElseThrow();

            assertThat(result.isFailure()).isTrue();
            assertThat(rulesOverview().queryCount()).isZero();
        }

        @Test
        @DisplayName("an eval() that throws at fire time is reported as a fire failure, "
                + "and everything that did fire before it is still reported")
        void anEvalThatThrowsIsReportedAsAFireFailure() {
            sessionWithAThrowingFunctionAndAMatchingFact();
            shell.execute("""
                    rule "prints"
                    when
                        Person()
                    then
                        System.out.println("EARLIER OUTPUT");
                    end
                    """);
            shell.execute("""
                    rule "eval-throws"
                    when
                        $p : Person()
                        eval(boom($p.getAge()) > 0)
                    then
                    end
                    """);

            Outcome result = shell.execute("/fire").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.FireFailed.class, failed -> {
                assertThat(failed.byRule())
                        .as("what did fire is not thrown away with the exception")
                        .extracting(Outcome.RuleFiring::ruleName)
                        .contains("prints");
                assertThat(failed.consequenceOutput())
                        .as("nor is what it printed")
                        .contains("EARLIER OUTPUT");
            });
        }

        @Test
        @DisplayName("a consequence that overflows the stack fails the /fire, and the "
                + "session survives - a StackOverflowError is not a RuntimeException")
        void aStackOverflowInAConsequenceDoesNotEndTheSession() {
            shell.execute("declare Person\n    age : int\nend");
            shell.execute("function int deep(int n) { return deep(n + 1); }");
            shell.execute("/insert Person(age = 1)");
            shell.execute("""
                    rule "deep"
                    when
                        Person()
                    then
                        System.out.println(deep(1));
                    end
                    """);

            Outcome result = assertThatFireReturns();

            assertThat(result.isFailure()).isTrue();
            assertThat(shell.execute("/facts").orElseThrow())
                    .as("the session is still usable afterward")
                    .isInstanceOf(Outcome.FactsListed.class);
        }

        private Outcome assertThatFireReturns() {
            return shell.execute("/fire").orElseThrow();
        }

        private Outcome.RulesOverview rulesOverview() {
            return (Outcome.RulesOverview) shell.execute("/rules").orElseThrow();
        }

        private void sessionWithAThrowingFunctionAndAMatchingFact() {
            shell.execute("declare Person\n    age : int\nend");
            shell.execute(BOOM);
            shell.execute("/insert Person(age = 1)");
        }
    }

    @Nested
    @DisplayName("/classpath remove (US-52)")
    class ClasspathRemoval {

        @TempDir
        Path tempDir;

        @Test
        @DisplayName("a refusal touches nothing: the entry, every snippet id and its text, every "
                + "fact handle and working memory are all exactly what they were (P-6)")
        void aRefusalTouchesNothing() {
            Path classes = CompiledClasses.intoDirectory(tempDir, "com.acme.Order", """
                    package com.acme;
                    public class Order { }
                    """);
            shell.execute("/classpath add " + classes);
            shell.execute("declare Person age : int end");
            shell.execute("""
                    rule "orders"
                    when com.acme.Order()
                    then
                    end
                    """.stripTrailing());
            shell.execute("/insert Person(age = 40)");

            List<String> snippetsBefore = shell.snippetStore().all().stream()
                    .map(s -> s.id().value() + ":" + s.verbatimSource())
                    .toList();
            long factsBefore = shell.ruleBase().session().getFactCount();
            List<Outcome.FactRow> rowsBefore = shell.allFactRows();

            Outcome outcome = shell.execute("/classpath remove " + classes + " --force").orElseThrow();

            assertThat(outcome).isInstanceOfSatisfying(Outcome.ClasspathRemovalRefused.class,
                    refused -> assertThat(refused.broken())
                            .as("the compiler's refusal is the dependency check (D-20)")
                            .isNotEmpty());
            assertThat(shell.classpathEntries()).contains(classes.toAbsolutePath().normalize().toString());
            assertThat(shell.snippetStore().all().stream()
                    .map(s -> s.id().value() + ":" + s.verbatimSource()).toList())
                    .isEqualTo(snippetsBefore);
            assertThat(shell.ruleBase().session().getFactCount()).isEqualTo(factsBefore);
            assertThat(shell.allFactRows())
                    .as("the same handles, still resolvable - nothing was rebuilt")
                    .isEqualTo(rowsBefore);
        }

        @Test
        @DisplayName("--force authorises losing facts and never authorises breaking a definition "
                + "- the probe runs either way")
        void forceSkipsTheConfirmationNeverTheProbe() {
            Path classes = CompiledClasses.intoDirectory(tempDir, "com.acme.Order", """
                    package com.acme;
                    public class Order { }
                    """);
            shell.execute("/classpath add " + classes);
            shell.execute("""
                    rule "orders"
                    when com.acme.Order()
                    then
                    end
                    """.stripTrailing());

            assertThat(shell.execute("/classpath remove " + classes + " --force").orElseThrow())
                    .as("no facts to lose, so --force has nothing to skip - and it is still refused")
                    .isInstanceOf(Outcome.ClasspathRemovalRefused.class);
        }

        @Test
        @DisplayName("a completed removal keeps every snippet id and its verbatim text, and "
                + "restarts fact ids at $1 because the session was discarded (C-21)")
        void aCompletedRemovalKeepsIdsAndRestartsFactHandles() throws Exception {
            Path unused = Files.createDirectory(tempDir.resolve("unused"));
            shell.execute("/classpath add " + unused);
            shell.execute("declare Person age : int end");
            shell.execute("/insert Person(age = 40)");

            List<String> snippetsBefore = shell.snippetStore().all().stream()
                    .map(s -> s.id().value() + ":" + s.verbatimSource())
                    .toList();

            Outcome outcome = shell.execute("/classpath remove " + unused + " --force").orElseThrow();

            assertThat(outcome).isInstanceOfSatisfying(Outcome.ClasspathRemoved.class, removed -> {
                assertThat(removed.retracted()).hasSize(1);
                assertThat(removed.retracted().getFirst().fields())
                        .as("read while the old rule base was still standing (C-16)")
                        .isNotEmpty();
            });
            assertThat(shell.classpathEntries()).isEmpty();
            assertThat(shell.snippetStore().all().stream()
                    .map(s -> s.id().value() + ":" + s.verbatimSource()).toList())
                    .as("no snippet was re-recorded - resources were replayed under their own paths")
                    .isEqualTo(snippetsBefore);
            assertThat(shell.ruleBase().factType("Person").orElse(null)).as("and the definitions still work").isNotNull();

            shell.execute("/insert Person(age = 41)");
            assertThat(shell.allFactRows())
                    .as("fact ids restart at $1: a handle from the discarded session is unusable")
                    .singleElement()
                    .satisfies(row -> assertThat(row.handleId()).isEqualTo(1));
        }
    }

    @Nested
    @DisplayName("a batch of classpath entries")
    class ClasspathBatch {

        private static final String RIVAL_PERSON = """
                package shell;
                public class Person {
                    private int unrelated;
                    public int getUnrelated() { return unrelated; }
                    public void setUnrelated(int unrelated) { this.unrelated = unrelated; }
                }
                """;

        @Test
        @DisplayName("is reported as one outcome carrying every entry, in the order given")
        void isOneOutcome(@TempDir Path dir) throws IOException {
            Path first = Files.createDirectory(dir.resolve("first"));
            Path second = Files.createDirectory(dir.resolve("second"));

            Outcome outcome = shell.addClasspathEntries(List.of(first, second));

            assertThat(outcome).isInstanceOfSatisfying(Outcome.ClasspathBatchExtended.class,
                    extended -> assertThat(extended.resolvedPaths())
                            .containsExactly(first.toString(), second.toString()));
            assertThat(shell.classpathEntries()).containsExactly(first.toString(), second.toString());
        }

        @Test
        @DisplayName("with one entry that does not exist appends nothing, and names that entry")
        void aMissingEntryAppendsNothing(@TempDir Path dir) throws IOException {
            Path valid = Files.createDirectory(dir.resolve("valid"));
            Path missing = dir.resolve("missing");

            Outcome outcome = shell.addClasspathEntries(List.of(valid, missing));

            assertThat(shell.classpathEntries()).as("the valid entry was not appended").isEmpty();
            assertThat(outcome).isEqualTo(new Outcome.ClasspathBatchRejected(
                    List.of(new Outcome.EntryRefusal(missing.toString(), "no such path")), List.of()));
        }

        @Test
        @DisplayName("names every refused entry with its own reason, a repeat counting as already present")
        void everyRefusalIsNamed(@TempDir Path dir) throws IOException {
            Path onSession = Files.createDirectory(dir.resolve("on-session"));
            Path repeated = Files.createDirectory(dir.resolve("repeated"));
            Path missing = dir.resolve("missing");
            shell.execute("/classpath add " + onSession);

            Outcome outcome = shell.addClasspathEntries(List.of(onSession, repeated, missing, repeated));

            assertThat(outcome).isEqualTo(new Outcome.ClasspathBatchRejected(List.of(
                    new Outcome.EntryRefusal(onSession.toString(), "already on the session classpath"),
                    new Outcome.EntryRefusal(missing.toString(), "no such path"),
                    new Outcome.EntryRefusal(repeated.toString(), "already on the session classpath")),
                    List.of()));
            assertThat(shell.classpathEntries()).containsExactly(onSession.toString());
        }

        @Test
        @DisplayName("that breaks an existing definition leaves the classpath unchanged and names the snippet")
        void aBreakingBatchChangesNothing(@TempDir Path dir) throws IOException {
            Path harmless = Files.createDirectory(dir.resolve("harmless"));
            Path rival = dev.kierat.drlshell.fixtures.CompiledClasses.intoDirectory(
                    dir, "shell.Person", RIVAL_PERSON);
            shell.execute("declare Person name : String end");
            shell.execute("/insert Person(name = \"Ann\")");

            Outcome outcome = shell.addClasspathEntries(List.of(harmless, rival));

            assertThat(shell.classpathEntries()).as("not even the harmless entry").isEmpty();
            assertThat(outcome).isInstanceOfSatisfying(Outcome.ClasspathBatchRejected.class, rejected -> {
                assertThat(rejected.refusals()).isEmpty();
                assertThat(rejected.broken()).singleElement()
                        .satisfies(broken -> assertThat(broken.name()).isEqualTo("Person"));
            });
            assertThat(shell.allFactRows()).as("working memory is intact").hasSize(1);
            assertThat(shell.execute("declare Other x : int end").orElseThrow())
                    .as("and the next snippet still builds").isInstanceOf(Outcome.Defined.class);
        }
    }
}
