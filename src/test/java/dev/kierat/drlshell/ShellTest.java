package dev.kierat.drlshell;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.kie.api.definition.type.FactType;

import dev.kierat.drlshell.definitions.SnippetKind;

/**
 * T8: {@code Shell.execute} is the single seam (D-7) — every assertion here is on the
 * {@code Outcome} it returns or on {@link Shell#factType}, the one other public method, never
 * on internals {@code Shell} does not expose. That is deliberate: it is the same discipline
 * the Cucumber steps in {@code acceptance/DeclareFactTypesSteps} already follow, and P-6 is
 * provable this way without a test-only backdoor into {@code SnippetStore} or {@code RuleBase}
 * — a failed redefinition leaving {@code factType(name)}'s identity untouched is exactly what
 * "the session is unchanged" means from a caller's point of view.
 */
class ShellTest {

    private final Shell shell = new Shell();

    @AfterEach
    void closeShell() {
        shell.close();
    }

    @Test
    @DisplayName("T8's own first failing test: three execute calls — declare, a field line, "
            + "end — return two continuation signals and then a Defined")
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
            + "with no buffering step — the shape ShellFixture.submit relies on")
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
    @DisplayName("redefining a type returns Replaced, naming both the new and previous "
            + "snippet ids, and factType still resolves under the fields just declared")
    void redefiningReturnsReplacedNamingBothIds() {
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

        assertThat(second).isInstanceOfSatisfying(Outcome.Replaced.class, replaced -> {
            assertThat(replaced.name()).isEqualTo("Person");
            assertThat(replaced.previousSnippetId()).isEqualTo(first.snippetId());
            assertThat(replaced.snippetId()).isNotEqualTo(first.snippetId());
            assertThat(replaced.fields())
                    .extracting(Outcome.FieldSpec::name)
                    .containsExactly("name", "age");
        });
    }

    @Nested
    @DisplayName("P-6: a rejected snippet leaves the session exactly as it was")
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
            assertThat(shell.factType("Dog")).isNull();
        }

        @Test
        @DisplayName("a failed redefinition leaves the previous generation of the type in "
                + "place, identity and all — not merely a same-shaped replacement")
        void aFailedRedefinitionLeavesThePreviousGenerationInPlace() {
            shell.execute("""
                    declare Cat
                        name : String
                    end
                    """);
            Class<?> before = shell.factType("Cat").getFactClass();

            Optional<Outcome> result = shell.execute("""
                    declare Cat extends NoSuchSupertype
                        name : String
                    end
                    """);

            assertThat(result.orElseThrow()).isInstanceOf(Outcome.Rejected.class);
            assertThat(shell.factType("Cat").getFactClass())
                    .as("C-6/D-13: the old generation must still be the one live, not a "
                            + "same-shaped rebuild of it")
                    .isSameAs(before);
        }
    }

    @Nested
    @DisplayName("rules (US-08 task T5)")
    class Rules {

        @Test
        @DisplayName("T5's own first failing test: a rule submitted against an "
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
        @DisplayName("redefining a rule returns Replaced, never a second Defined — "
                + "SnippetStore's redefinition bookkeeping (task T2) is exercised, not "
                + "bypassed")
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
                + "diagnostic, exactly as an unresolvable 'declare ... extends' is (US-15)")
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
                + "for the engine to default (C-9)")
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
    @DisplayName("rule redefinition regression at the Shell level (US-08 task T8)")
    class RuleRedefinitionRegression {

        @Test
        @DisplayName("T8's own first failing test: redefining a rule with a different "
                + "consequence, then firing, runs the new consequence, not the old one's — "
                + "end to end through Shell.execute, not through RuleBase directly")
        void redefiningARuleRunsTheNewConsequenceNotTheOld() throws Exception {
            shell.execute("""
                    declare Person
                        name : String
                        age  : int
                        tag  : String
                    end
                    """);
            Class<?> personClassBeforeAnyRule = shell.factType("Person").getFactClass();

            FactType personType = shell.factType("Person");
            Object ann = personType.newInstance();
            personType.set(ann, "name", "Ann");
            personType.set(ann, "age", 30);
            var annHandle = shell.session().insert(ann);
            // C-10 workaround: a no-op fire, before any rule exists yet to match Ann.
            shell.session().fireAllRules();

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

            shell.session().fireAllRules();

            assertThat(shell.factType("Person").getFactClass())
                    .as("C-2: redefining a rule must never regenerate the declared type")
                    .isSameAs(personClassBeforeAnyRule);
            assertThat(shell.session().getFactHandle(ann))
                    .as("the fact inserted before either rule existed must still be present, "
                            + "under the very same handle, not merely a same-shaped one")
                    .isEqualTo(annHandle);
            assertThat(shell.session().getFactCount()).isEqualTo(1);
            assertThat(personType.get(ann, "tag"))
                    .as("the new rule's consequence is what fires, not the replaced one's")
                    .isEqualTo("second version");
        }
    }

    @Nested
    @DisplayName("buffering (the US-12 subset T8 needs)")
    class Buffering {

        @Test
        @DisplayName("/cancel discards a pending snippet and reports it, with no exception "
                + "and no Defined ever produced for it")
        void cancelDiscardsThePendingSnippet() {
            assertThat(shell.execute("declare Person")).isEmpty();

            Optional<Outcome> result = shell.execute("/cancel");

            assertThat(result.orElseThrow()).isInstanceOf(Outcome.NoOp.class);
            assertThat(shell.factType("Person")).isNull();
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
                + "the buffer survives to complete normally afterwards")
        void anUnrelatedCommandIsRefusedAndTheBufferSurvives() {
            assertThat(shell.execute("declare Person")).isEmpty();

            Optional<Outcome> refusal = shell.execute("/list");
            assertThat(refusal.orElseThrow()).isInstanceOf(Outcome.NoOp.class);

            assertThat(shell.execute("    name : String")).as("the buffer was preserved").isEmpty();
            assertThat(shell.execute("end").orElseThrow()).isInstanceOf(Outcome.Defined.class);
        }
    }

    @Test
    @DisplayName("execute never throws for user input, even input that is neither a command "
            + "nor a recognised DRL construct")
    void executeNeverThrowsForUnrecognisedInput() {
        assertThatCode(() -> {
            Optional<Outcome> result = shell.execute("banana");
            assertThat(result.orElseThrow()).isInstanceOf(Outcome.NoOp.class);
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
                                .isEmpty()));
    }

    @Test
    @DisplayName("a recognised-but-unsupported construct (a query) does not throw, and reports "
            + "a no-op rather than pretending to have installed it")
    void aRecognisedButUnsupportedConstructIsANoOp() {
        Optional<Outcome> result = shell.execute("""
                query "adults"()
                end
                """);

        assertThat(result.orElseThrow()).isInstanceOf(Outcome.NoOp.class);
    }

    @Test
    @DisplayName("--quiet is Shell's caller's concern, not execute's: Defined always carries "
            + "the full Outcome, unsuppressed")
    void executeItselfNeverSuppressesConfirmations() {
        // TextRenderer (T7) owns --quiet suppression at render time; Shell.execute's job is
        // only to report what happened, which is always the full Outcome (P-7).
        List<Outcome> outcomes = List.of(shell.execute("""
                declare Person
                    name : String
                end
                """).orElseThrow());

        assertThat(outcomes).allSatisfy(o -> assertThat(o).isInstanceOf(Outcome.Defined.class));
    }
}
