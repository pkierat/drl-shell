package dev.kierat.drlshell;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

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
                    assertThat(defined.typeName()).isEqualTo("Person");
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
            assertThat(replaced.typeName()).isEqualTo("Person");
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
    @DisplayName("a recognised-but-unsupported construct (a rule) does not throw, and reports "
            + "a no-op rather than pretending to have installed it")
    void aRecognisedButUnsupportedConstructIsANoOp() {
        Optional<Outcome> result = shell.execute("""
                rule "adult"
                when
                then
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
