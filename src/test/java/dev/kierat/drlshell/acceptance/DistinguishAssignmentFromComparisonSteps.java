package dev.kierat.drlshell.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import io.cucumber.java.en.And;
import io.cucumber.java.en.Then;

import dev.kierat.drlshell.Outcome;

/**
 * Steps for {@code features/distinguish-assignment-from-comparison.feature} (US-11b, task T6).
 *
 * <p>Reuses {@code InsertFactsSteps}' {@code "I type {string}"} step, {@code
 * DeclareFactTypesSteps}' {@code "a type {string} has already been declared:"} step, and
 * {@code InsertFactsSteps}' own {@code "nothing is inserted"} step — none of those are this
 * story's own concern to re-implement, the same reuse discipline every other {@code *Steps}
 * class in this package already follows.
 */
public class DistinguishAssignmentFromComparisonSteps {

    private final ShellFixture fixture;

    public DistinguishAssignmentFromComparisonSteps(ShellFixture fixture) {
        this.fixture = fixture;
    }

    @Then("a located error states that = assigns and == matches")
    public void aLocatedErrorStatesThatEqualsAssignsAndDoubleEqualsMatches() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.Rejected.class,
                rejected -> assertThat(rejected.diagnostics()).singleElement().satisfies(d -> {
                    assertThat(d.message()).contains("=");
                    assertThat(d.message()).contains("==");
                }));
    }

    @And("it names \\/delete's argument as a constraint pattern")
    public void itNamesDeletesArgumentAsAConstraintPattern() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.Rejected.class,
                rejected -> assertThat(rejected.diagnostics()).singleElement().satisfies(
                        d -> assertThat(d.message()).contains("/delete's argument").contains("constraint pattern")));
    }

    @And("nothing is deleted")
    public void nothingIsDeleted() {
        assertThat(fixture.factCount()).isZero();
    }

    @Then("a located error states that a value position takes =")
    public void aLocatedErrorStatesThatAValuePositionTakesEquals() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.Rejected.class,
                rejected -> assertThat(rejected.diagnostics()).singleElement().satisfies(
                        d -> assertThat(d.message()).contains("value position").contains("=")));
    }

    @Then("both are accepted, each in its own position")
    public void bothAreAcceptedEachInItsOwnPosition() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.FactReplaced.class, replaced -> {
            assertThat(replaced.typeName()).isEqualTo("Person");
            assertThat(replaced.fields()).contains(new Outcome.FieldValue("age", "31"));
        });
    }

    @Then("no command reads = as == or == as =, with or without a warning")
    public void noCommandReadsEqualsAsDoubleEqualsOrTheReverse() {
        fixture.submit("/insert Person(name = \"Ann\", age = 30)");
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.Inserted.class);

        // /insert's value slot: '==' is never silently read as '=' — the fact is refused,
        // not constructed with a wrong value.
        fixture.submit("/insert Person(name == \"Ann\")");
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.Rejected.class);
        assertThat(fixture.factCount()).isEqualTo(1);

        // /delete's constraint slot: '=' is never silently read as '==' — the fact named $1
        // is never touched by a comparison the author did not actually write.
        fixture.submit("/delete Person(name = \"Ann\")");
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.Rejected.class);
        assertThat(fixture.factCount()).isEqualTo(1);

        // /facts's constraint slot (US-11b/D5): the same guard, the third command it protects.
        fixture.submit("/facts Person(name = \"Ann\")");
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.Rejected.class);
    }
}
