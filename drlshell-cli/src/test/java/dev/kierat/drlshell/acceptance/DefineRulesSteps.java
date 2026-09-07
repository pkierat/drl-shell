package dev.kierat.drlshell.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.definitions.SnippetKind;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;
import org.kie.api.definition.type.FactType;

/**
 * Steps for {@code features/define-rules.feature}.
 *
 * <p>Reuses {@link DeclareFactTypesSteps}' {@code "a type {string} has already been declared:"} and
 * {@code "I enter a complete {string} block:"} steps - both are generic over the construct they
 * submit, so declaring "rule" a second time here would be a duplicate step definition, not a new
 * one.
 *
 * <p>Written before {@code Shell} dispatches {@code RULE} snippets anywhere past
 * {@code Outcome.NoOp} - every scenario here is expected to fail for that reason until the
 * production code lands.
 */
public class DefineRulesSteps {

    private final ShellFixture fixture;

    public DefineRulesSteps(ShellFixture fixture) {
        this.fixture = fixture;
    }

    @Given("a {string} fact with name {string} and age {int} is already in working memory")
    public void aFactWithNameAndAgeIsAlreadyInWorkingMemory(String typeName, String name, int age)
            throws Exception {
        FactType type = fixture.shell().ruleBase().factType(typeName).orElse(null);
        Object fact = type.newInstance();
        type.set(fact, "name", name);
        type.set(fact, "age", age);
        fixture.insertFact(fact);
    }

    @Given("a rule {string} already exists:")
    public void aRuleAlreadyExists(String ruleName, String block) {
        fixture.submit(block);
        assertThat(fixture.lastOutcome())
                .as("precondition: rule %s must exist before the scenario's real action", ruleName)
                .isInstanceOfSatisfying(Outcome.Defined.class,
                        defined -> assertThat(defined.name()).isEqualTo(ruleName));
    }

    @When("I define a rule named {string} again:")
    public void iDefineARuleNamedAgain(String ruleName, String block) {
        fixture.submit(block);
    }

    @When("I enter a rule with no name:")
    public void iEnterARuleWithNoName(String block) {
        fixture.submit(block);
    }

    @When("the engine fires all rules")
    public void theEngineFiresAllRules() {
        fixture.fireAllRules();
    }

    @Then("the rule is compiled into the KieBase and confirmed by name")
    public void theRuleIsCompiledIntoTheKieBaseAndConfirmedByName() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.Defined.class,
                defined -> assertThat(defined.kind()).isEqualTo(SnippetKind.RULE));
    }

    @Then("it is evaluated against the fact already in working memory")
    public void itIsEvaluatedAgainstTheFactAlreadyInWorkingMemory() {
        FactType personType = fixture.shell().ruleBase().factType("Person").orElse(null);
        assertThat(personType.get(fixture.lastInsertedFact(), "tag")).isEqualTo("adult");
    }

    @Then("the attribute is applied as it would be in a compiled DRL file")
    public void theAttributeIsAppliedAsItWouldBeInACompiledDrlFile() {
        FactType personType = fixture.shell().ruleBase().factType("Person").orElse(null);
        assertThat(personType.get(fixture.lastInsertedFact(), "order"))
                .as("the higher-salience rule must win the race to set the field first")
                .isEqualTo(1);
    }

    @Then("the shell assigns a name of a stable, documented shape that the user could never "
            + "type by hand, and reports it")
    public void theShellAssignsAStableGeneratedNameAndReportsIt() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.Defined.class,
                defined -> assertThat(defined.name()).matches("\\$anon\\$\\d+"));
    }

    @Then("the old rule is replaced, not duplicated")
    public void theOldRuleIsReplacedNotDuplicated() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.Replaced.class,
                replaced -> assertThat(replaced.name()).isEqualTo("adult"));
    }

    @Then("the shell reports that the rule was replaced")
    public void theShellReportsThatTheRuleWasReplaced() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.Replaced.class,
                replaced -> assertThat(replaced.previousSnippetId()).isNotEqualTo(replaced.snippetId()));
    }

    @Then("all facts remain in working memory")
    public void allFactsRemainInWorkingMemory() {
        assertThat(fixture.factCount())
                .as("redefining a rule must not disturb working memory")
                .isEqualTo(1);
    }

    @Then("the declared type is unchanged")
    public void theDeclaredTypeIsUnchanged() {
        assertThat(fixture.shell().ruleBase().factType("Person").orElse(null).getFactClass().isInstance(fixture.lastInsertedFact()))
                .as("the fact inserted under the old rule must still be a Person: "
                        + "redefining a rule must never regenerate the declared type")
                .isTrue();
    }

    @Then("the next firing uses the new rule")
    public void theNextFiringUsesTheNewRule() {
        fixture.fireAllRules();
        FactType personType = fixture.shell().ruleBase().factType("Person").orElse(null);
        assertThat(personType.get(fixture.lastInsertedFact(), "tag")).isEqualTo("second version");
    }

    @Then("an unresolvable type is reported as an error")
    public void anUnresolvableTypeIsReportedAsAnError() {
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.Rejected.class);
    }

    @Then("the previously declared type is unaffected")
    public void thePreviouslyDeclaredTypeIsUnaffected() {
        assertThat(fixture.shell().ruleBase().factType("Person").orElse(null))
                .as("a rejected rule must not disturb an earlier, unrelated declaration")
                .isNotNull();
    }
}
