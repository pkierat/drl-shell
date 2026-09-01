package dev.kierat.drlshell.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.definitions.SnippetKind;
import dev.kierat.drlshell.render.TextRenderer;

/**
 * Steps for {@code features/define-functions.feature} (US-09, task T9).
 *
 * <p>Reuses {@code InsertFactsSteps}' {@code "I type {string}"} step and {@code
 * AddImportsSteps}' {@code rendered()}-shaped assertions. Written and watched failing -
 * undefined, for every step this class defines - before {@code EvalCommand} or {@code
 * Shell.submitFunction} existed (P-2).
 */
public class DefineFunctionsSteps {

    private static final TextRenderer.Options PLAIN =
            new TextRenderer.Options(false, false, TextRenderer.DEFAULT_TABLE_WIDTH);

    private final ShellFixture fixture;

    public DefineFunctionsSteps(ShellFixture fixture) {
        this.fixture = fixture;
    }

    // ---------------------------------------------------------------------------- preconditions

    @Given("a function named {string} already exists:")
    public void aFunctionNamedAlreadyExists(String ignoredName, String declaration) {
        fixture.submit(declaration);
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.Defined.class);
    }

    @Given("a fact has already been matched and fired over by a rule that calls a function")
    public void aFactHasAlreadyBeenMatchedAndFiredOver() {
        fixture.submit("function int twice(int n) { return n * 2; }");
        fixture.submit("""
                declare Num
                    v : int
                end
                """);
        fixture.submit("""
                rule "uses twice"
                when
                    $n : Num()
                then
                    twice($n.getV());
                end
                """);
        fixture.submit("/insert Num(v = 5)");
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.Inserted.class);
        fixture.submit("/fire");
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.RulesFired.class,
                fired -> assertThat(fired.total())
                        .as("the fact must already be matched and fired over before the "
                                + "redefinition")
                        .isEqualTo(1));
    }

    // ---------------------------------------------------------------------------------- actions

    @When("I enter a complete DRL function declaration:")
    public void iEnterACompleteFunctionDeclaration(String declaration) {
        fixture.submit(declaration);
    }

    @When("I define a function whose name already exists:")
    public void iDefineAFunctionWhoseNameAlreadyExists(String declaration) {
        fixture.submit(declaration);
    }

    @When("I redefine that function:")
    public void iRedefineThatFunction(String declaration) {
        fixture.submit(declaration);
    }

    @When("I type {string} with no command prefix")
    public void iTypeWithNoCommandPrefix(String line) {
        fixture.submit(line);
    }

    // ------------------------------------------------------------------------------- assertions

    @Then("it is compiled and confirmed with its signature")
    public void itIsCompiledAndConfirmedWithItsSignature() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.Defined.class, defined -> {
            assertThat(defined.kind()).isEqualTo(SnippetKind.FUNCTION);
            assertThat(defined.name()).isEqualTo("twice");
        });
        assertThat(rendered()).contains("twice").contains("n: int");
    }

    @Then("it is callable from rules, queries and other functions")
    public void itIsCallableFromRulesQueriesAndOtherFunctions() {
        fixture.submit("""
                declare Num
                    v : int
                end
                """);

        fixture.submit("""
                rule "r"
                when
                    $n : Num()
                then
                    System.out.println(twice($n.getV()));
                end
                """);
        assertThat(fixture.lastOutcome())
                .as("callable from a rule's consequence")
                .isInstanceOf(Outcome.Defined.class);

        // US-10's named "query ... end" definition does not exist yet - the ad-hoc /query
        // command (US-24) is a genuine Drools query under the hood (D-10), and proves the
        // same claim honestly: a function is callable from a query's constraint.
        fixture.submit("/query $n : Num(twice(v) > 8)");
        assertThat(fixture.lastOutcome())
                .as("callable from a query's constraint")
                .isInstanceOf(Outcome.QueryResult.class);

        fixture.submit("function int quad(int n) { return twice(twice(n)); }");
        assertThat(fixture.lastOutcome())
                .as("callable from another function")
                .isInstanceOf(Outcome.Defined.class);
    }

    @Then("the new definition replaces the old one")
    public void theNewDefinitionReplacesTheOldOne() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.Replaced.class,
                replaced -> assertThat(replaced.kind()).isEqualTo(SnippetKind.FUNCTION));
    }

    @Then("a fact matched for the first time after the redefinition uses the new behaviour")
    public void aFactMatchedForTheFirstTimeAfterTheRedefinitionUsesTheNewBehaviour() {
        fixture.submit("""
                declare Num
                    v : int
                end
                """);
        fixture.submit("""
                rule "r"
                when
                    $n : Num()
                then
                    insert(new java.util.concurrent.atomic.AtomicInteger(twice($n.getV())));
                end
                """);
        fixture.submit("/insert Num(v = 7)");
        fixture.submit("/fire");

        boolean sawNewBehaviour = fixture.shell().session().getObjects().stream()
                .filter(java.util.concurrent.atomic.AtomicInteger.class::isInstance)
                .map(java.util.concurrent.atomic.AtomicInteger.class::cast)
                .anyMatch(value -> value.get() == 700);
        assertThat(sawNewBehaviour)
                .as("a fact matched for the first time after redefinition sees twice(7) == 700")
                .isTrue();
    }

    @Then("the next \\/fire does not re-run that rule for that fact")
    public void theNextFireDoesNotReRunThatRuleForThatFact() {
        fixture.submit("/fire");
        assertThat(fixture.lastOutcome()).isEqualTo(
                new Outcome.RulesFired(0, java.util.List.of(), false, ""));
    }

    @Then("only a fact matched for the first time afterwards sees the new behaviour")
    public void onlyAFactMatchedForTheFirstTimeAfterwardsSeesTheNewBehaviour() {
        fixture.submit("/insert Num(v = 9)");
        fixture.submit("/fire");
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.RulesFired.class,
                fired -> assertThat(fired.total())
                        .as("only the newly inserted fact matches for the first time")
                        .isEqualTo(1));
    }

    @Then("the expression is evaluated in the session context and its value is printed")
    public void theExpressionIsEvaluatedAndItsValueIsPrinted() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.Evaluated.class,
                evaluated -> assertThat(evaluated.rendered()).isEqualTo("80.0"));
    }

    @Then("the session is not modified")
    public void theSessionIsNotModified() {
        assertThat(fixture.shell().session().getFactCount()).isZero();
        assertThat(fixture.shell().session().fireAllRules()).isZero();
    }

    @Then("an error states that bare input must be a DRL definition")
    public void anErrorStatesThatBareInputMustBeADrlDefinition() {
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.NotADefinition.class);
        assertThat(rendered()).contains("is not a DRL definition");
    }

    @Then("it suggests {string}")
    public void itSuggests(String suggestion) {
        assertThat(rendered()).contains(suggestion);
    }

    @Then("nothing is evaluated")
    public void nothingIsEvaluated() {
        assertThat(fixture.lastOutcome()).isNotInstanceOf(Outcome.Evaluated.class);
    }

    // ----------------------------------------------------------------------------------- helpers

    private String rendered() {
        return TextRenderer.render(fixture.lastOutcome(), PLAIN).orElseThrow();
    }
}
