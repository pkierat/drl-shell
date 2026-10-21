package dev.kierat.drlshell.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

import io.cucumber.datatable.DataTable;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;

import org.kie.api.runtime.rule.FactHandle;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.render.TextRenderer;

/**
 * Steps for {@code features/keep-facts-across-a-redefinition.feature}, and for the two scenarios
 * of {@code redefine-fact-type.feature} and {@code fire-a-single-agenda-group.feature} that keeping
 * facts added.
 *
 * <p>Reuses {@code DeclareFactTypesSteps}' declaration steps, {@code InsertFactsSteps}' {@code "I
 * type"} steps, {@code DefineRulesSteps}' and {@code DefineFunctionsSteps}' definition steps, and
 * {@code RedefineFactTypeSteps}' steps for a retracted or kept type.
 */
public class KeepFactsAcrossARedefinitionSteps {

    private static final TextRenderer.Options PLAIN =
            new TextRenderer.Options(false, false, TextRenderer.DEFAULT_TABLE_WIDTH);

    private final ShellFixture fixture;
    private Object classpathFact;
    private FactHandle classpathHandle;

    public KeepFactsAcrossARedefinitionSteps(ShellFixture fixture) {
        this.fixture = fixture;
    }

    @Given("a classpath fact is in working memory")
    public void aClasspathFactIsInWorkingMemory() {
        classpathFact = new StringBuilder("classpath");
        classpathHandle = fixture.shell().ruleBase().session().insert(classpathFact);
    }

    @When("I redeclare {string} with the fields {string}")
    public void iRedeclareWithTheFields(String typeName, String fields) {
        String body = Arrays.stream(fields.split(","))
                .map(field -> "    " + field.strip())
                .collect(Collectors.joining("\n"));
        fixture.submit("declare " + typeName + "\n" + body + "\nend");
    }

    @When("I define a rule carrying an agenda group:")
    public void iDefineARuleCarryingAnAgendaGroup(String rule) {
        fixture.submit(rule);
    }

    @Then("the shell reports it kept {int} fact\\(s) and lists none as retracted")
    public void theShellReportsItKept(int kept) {
        assertThat(redefined()).satisfies(redefined -> {
            assertThat(redefined.kept()).isEqualTo(kept);
            assertThat(redefined.retracted()).isEmpty();
        });
        assertThat(rendered()).contains("Kept " + kept + " fact(s).").doesNotContain("Retracted");
    }

    @Then("the facts are still in working memory under their ids, with their values:")
    public void theFactsAreStillInWorkingMemory(DataTable expected) {
        List<String> listed = rows().stream()
                .map(row -> row.handleId() + " " + literal(row))
                .toList();
        assertThat(listed).containsExactlyElementsOf(expected.asMaps().stream()
                .map(row -> row.get("id") + " " + row.get("fact"))
                .toList());
    }

    @Then("{string} fires {int} times under the new definition")
    public void firesTimesUnderTheNewDefinition(String rule, int times) {
        assertFires(rule, times);
    }

    @Then("{string} fires {int} times under the previous definition")
    public void firesTimesUnderThePreviousDefinition(String rule, int times) {
        assertFires(rule, times);
    }

    // The kept fact is the last one this scenario inserted.
    @Then("the {string} fact is kept")
    public void theFactIsKept(String typeName) {
        Outcome.Inserted inserted = fixture.lastOutcomeOfType(Outcome.Inserted.class);
        assertThat(inserted.typeName()).isEqualTo(typeName);
        assertThat(rows()).filteredOn(row -> row.typeName().equals(typeName))
                .as("still in working memory, under its id and with its values")
                .singleElement().satisfies(row -> {
                    assertThat(row.handleId()).isEqualTo(inserted.handleId());
                    assertThat(row.fields().stream().map(KeepFactsAcrossARedefinitionSteps::normalized))
                            .containsExactlyInAnyOrderElementsOf(
                                    inserted.fields().stream().map(KeepFactsAcrossARedefinitionSteps::normalized).toList());
                });
        assertThat(redefined().retracted()).extracting(Outcome.FactRow::typeName).doesNotContain(typeName);
    }

    @Then("the {string} fact is retracted")
    public void theFactIsRetracted(String typeName) {
        assertThat(redefined().retracted()).extracting(Outcome.FactRow::typeName).containsExactly(typeName);
        assertThat(rows()).extracting(Outcome.FactRow::typeName).doesNotContain(typeName);
    }

    @Then("the {string} fact is retracted and listed as {string}")
    public void theFactIsRetractedAndListedAs(String typeName, String literal) {
        theFactIsRetracted(typeName);
        assertThat(rendered()).contains("  " + literal);
    }

    @Then("the retracted facts are exactly those of {string}")
    public void theRetractedFactsAreExactlyThoseOf(String typeName) {
        assertThat(redefined().retracted()).extracting(Outcome.FactRow::typeName).containsExactly(typeName);
    }

    @Then("the retracted facts are exactly those of {string} and {string}")
    public void theRetractedFactsAreExactlyThoseOf(String first, String second) {
        assertThat(redefined().retracted()).extracting(Outcome.FactRow::typeName)
                .containsExactlyInAnyOrder(first, second);
    }

    @Then("the classpath fact is the same object it was")
    public void theClasspathFactIsTheSameObject() {
        assertThat(fixture.shell().ruleBase().session().getObject(classpathHandle)).isSameAs(classpathFact);
    }

    @Then("the shell says {int} live fact\\(s) are eligible to match and fire again")
    public void theShellSaysLiveFactsAreEligible(int count) {
        assertThat(lastRedefinition()).isInstanceOfSatisfying(Outcome.WorkingMemoryRefreshed.class,
                refreshed -> assertThat(refreshed.refiredEligibleCount()).isEqualTo(count));
        assertThat(rendered()).contains(count + " live fact(s) carried over and eligible to match and fire again");
    }

    @Then("the shell says nothing about facts being eligible to fire again")
    public void theShellSaysNothingAboutFactsBeingEligible() {
        assertThat(lastRedefinition()).isInstanceOf(Outcome.TypeRedefined.class);
        assertThat(rendered()).doesNotContain("eligible to match and fire again");
    }

    @Then("working memory is exactly as it was")
    public void workingMemoryIsExactlyAsItWas() {
        assertThat(rows().stream().map(row -> row.handleId() + " " + literal(row)).toList()).containsExactly(
                "1 Person(name=\"Ann\", age=30)",
                "2 Order(total=9.99)",
                "3 StringBuilder");
        assertThat(fixture.shell().ruleBase().session().getObject(classpathHandle)).isSameAs(classpathFact);
    }

    @Then("the live build's rejection leaves the previous Person definition in force")
    public void theLiveBuildsRejectionLeavesThePreviousDefinitionInForce() {
        assertThat(fixture.lastOutcome().isFailure()).isTrue();
        assertThat(failed()).isNotNull();
        assertThat(fixture.shell().ruleBase().factType("Person").orElseThrow().getFields())
                .extracting("name").containsExactly("name", "age");
        assertThat(fixture.shell().ruleBase().factType("Person").orElseThrow().getField("age").getType())
                .isEqualTo(int.class);
    }

    @Then("every declared fact is put back under the id it had, and none is listed as retracted")
    public void everyDeclaredFactIsPutBack() {
        assertThat(failed().retracted()).isEmpty();
        assertThat(rows().stream().map(row -> row.handleId() + " " + literal(row)).toList()).startsWith(
                "1 Person(name=\"Ann\", age=30)",
                "2 Order(total=9.99)");
    }

    @Then("the shell states plainly that it could not fully honor its usual guarantee")
    public void theShellStatesPlainlyThatItCouldNotFullyHonorItsUsualGuarantee() {
        assertThat(rendered())
                .contains("Snippet rejected. The previous definition of Person remains in force.")
                .doesNotContain("Rule base and working memory unchanged");
    }

    @Then("it reports it put back {int} fact\\(s), and that {int} live fact\\(s) are eligible to match and fire again")
    public void itReportsWhatItPutBack(int kept, int live) {
        assertThat(failed().kept()).isEqualTo(kept);
        assertThat(rendered())
                .contains("Put back " + kept + " fact(s) under the restored definitions.")
                .contains("Working memory refreshed for the rejected redefinition - " + live
                        + " live fact(s) carried over and eligible to match and fire again.");
    }

    @Then("the shell reports that {string} belongs to a working memory that no longer exists")
    public void theShellReportsThatTheIdIsStale(String id) {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.StaleReference.class,
                stale -> assertThat(stale.message()).contains(id).contains("no longer holds"));
    }

    @Then("{string} still addresses the carried-over fact {string}")
    public void stillAddressesTheCarriedOverFact(String id, String name) {
        fixture.submit("/facts " + id);
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.FactInspected.class,
                inspected -> assertThat(inspected.fields()).anySatisfy(
                        field -> assertThat(field.value()).isEqualTo("\"" + name + "\"")));
    }

    private void assertFires(String rule, int times) {
        fixture.submit("/fire");
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.RulesFired.class,
                fired -> assertThat(fired.byRule()).containsExactly(new Outcome.RuleFiring(rule, times)));
    }

    private Outcome.TypeRedefined redefined() {
        Outcome outcome = unwrapped(lastRedefinition());
        assertThat(outcome).isInstanceOf(Outcome.TypeRedefined.class);
        return (Outcome.TypeRedefined) outcome;
    }

    private Outcome.TypeRedefinitionFailed failed() {
        Outcome outcome = unwrapped(lastRedefinition());
        assertThat(outcome).isInstanceOf(Outcome.TypeRedefinitionFailed.class);
        return (Outcome.TypeRedefinitionFailed) outcome;
    }

    private static Outcome unwrapped(Outcome outcome) {
        return outcome instanceof Outcome.WorkingMemoryRefreshed refreshed ? refreshed.inner() : outcome;
    }

    // Listing below goes around the fixture, so the last outcome stays the redefinition's.
    private Outcome lastRedefinition() {
        return fixture.lastOutcome();
    }

    private String rendered() {
        return TextRenderer.render(lastRedefinition(), PLAIN).orElseThrow();
    }

    private List<Outcome.FactRow> rows() {
        return ((Outcome.FactsListed) fixture.shell().execute("/facts").orElseThrow()).rows();
    }

    // A widened number renders in its new type's spelling, 30.0 for 30, and is the same value.
    private static Outcome.FieldValue normalized(Outcome.FieldValue field) {
        try {
            return new Outcome.FieldValue(field.name(),
                    new BigDecimal(field.value()).stripTrailingZeros().toPlainString());
        } catch (NumberFormatException notANumber) {
            return field;
        }
    }

    private static String literal(Outcome.FactRow row) {
        if (row.fields().isEmpty()) {
            return row.typeName();
        }
        return row.typeName() + "(" + row.fields().stream()
                .map(field -> field.name() + "=" + field.value())
                .collect(Collectors.joining(", ")) + ")";
    }
}
