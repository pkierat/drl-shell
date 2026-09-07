package dev.kierat.drlshell.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import dev.kierat.drlshell.Outcome;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;
import org.kie.api.definition.type.FactType;

/**
 * Steps for {@code features/declare-fact-types.feature}.
 *
 * <p>Drives {@link dev.kierat.drlshell.Shell#execute} directly rather than a terminal,
 * through the designated test seam - exactly the seam {@code InteractiveDriver} also call, so these
 * scenarios exercise the real path a terminal session takes, minus the terminal itself.
 */
public class DeclareFactTypesSteps {

    private final ShellFixture fixture;

    public DeclareFactTypesSteps(ShellFixture fixture) {
        this.fixture = fixture;
    }

    @Given("a type {string} has already been declared:")
    public void aTypeHasAlreadyBeenDeclared(String typeName, String declaration) {
        fixture.submit(declaration);
        assertThat(fixture.lastOutcome())
                .as("precondition: %s must exist before the scenario's real action", typeName)
                .isInstanceOfSatisfying(Outcome.Defined.class,
                        defined -> assertThat(defined.name()).isEqualTo(typeName));
    }

    @When("I enter a complete {string} block:")
    public void iEnterACompleteBlock(String label, String declaration) {
        fixture.submit(declaration);
    }

    @When("I declare {string} again:")
    public void iDeclareAgain(String typeName, String declaration) {
        fixture.submit(declaration);
    }

    @Then("the type is generated and confirmed with its field list, in declaration order")
    public void theTypeIsGeneratedAndConfirmedWithItsFieldListInDeclarationOrder() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.Defined.class,
                defined -> assertThat(defined.fields())
                        .extracting(Outcome.FieldSpec::name, Outcome.FieldSpec::type)
                        .containsExactly(
                                org.assertj.core.groups.Tuple.tuple("name", "String"),
                                org.assertj.core.groups.Tuple.tuple("age", "int")));
    }

    @Then("the type is registered in the rule base under its declared name")
    public void theTypeIsRegisteredInTheRuleBaseUnderItsDeclaredName() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.Defined.class,
                defined -> assertThat(defined.name()).isEqualTo("Person"));
        assertThat(fixture.shell().ruleBase().factType("Person").orElse(null))
                .as("the generated type is reachable by name through the rule base")
                .isNotNull();
    }

    @Then("an instance of it can be constructed, with its fields set, through the generated "
            + "type itself, independently of any other command")
    public void anInstanceCanBeConstructedThroughTheGeneratedTypeItself() throws Exception {
        FactType personType = fixture.shell().ruleBase().factType("Person").orElse(null);
        Object ann = personType.newInstance();
        personType.set(ann, "name", "Ann");
        personType.set(ann, "age", 30);

        assertThat(personType.get(ann, "name")).isEqualTo("Ann");
        assertThat(personType.get(ann, "age")).isEqualTo(30);
    }

    @Then("the annotations are honoured by the generated type")
    public void theAnnotationsAreHonouredByTheGeneratedType() throws Exception {
        FactType orderType = fixture.shell().ruleBase().factType("Order").orElse(null);

        Object sameKeyDifferentTotal1 = orderType.newInstance();
        orderType.set(sameKeyDifferentTotal1, "id", "A1");
        orderType.set(sameKeyDifferentTotal1, "total", 100.0);

        Object sameKeyDifferentTotal2 = orderType.newInstance();
        orderType.set(sameKeyDifferentTotal2, "id", "A1");
        orderType.set(sameKeyDifferentTotal2, "total", 999.0);

        Object differentKey = orderType.newInstance();
        orderType.set(differentKey, "id", "A2");
        orderType.set(differentKey, "total", 100.0);

        assertThat(sameKeyDifferentTotal1)
                .as("@key makes equals()/hashCode() consider only the key field(s)")
                .isEqualTo(sameKeyDifferentTotal2)
                .isNotEqualTo(differentKey);
        assertThat(sameKeyDifferentTotal1.hashCode()).isEqualTo(sameKeyDifferentTotal2.hashCode());
    }

    @Then("the supertype is resolved from declared types and imports")
    public void theSupertypeIsResolvedFromDeclaredTypesAndImports() {
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.Defined.class);
    }

    @Then("an instance of the new type is also an instance of the supertype")
    public void anInstanceOfTheNewTypeIsAlsoAnInstanceOfTheSupertype() throws Exception {
        Outcome.Defined defined = (Outcome.Defined) fixture.lastOutcome();
        FactType subType = fixture.shell().ruleBase().factType(defined.name()).orElse(null);
        Object instance = subType.newInstance();

        Class<?> superclass = subType.getFactClass().getSuperclass();
        assertThat(superclass)
                .as("declaring 'extends' must select a real supertype, not just Object")
                .isNotEqualTo(Object.class);
        assertThat(superclass.isInstance(instance)).isTrue();
    }

    @Then("an unresolvable supertype is reported as an error")
    public void anUnresolvableSupertypeIsReportedAsAnError() {
        assertThat(fixture.lastOutcome())
                .as("the engine itself throws an uncaught exception here rather than "
                        + "returning a Message naming the missing type; RuleBase must catch "
                        + "that and report it as an ordinary Rejected outcome")
                .isInstanceOf(Outcome.Rejected.class);
    }

    @Then("the session is unchanged")
    public void theSessionIsUnchanged() {
        assertThat(fixture.shell().ruleBase().factType("Dog").orElse(null))
                .as("a rejected declaration must not have been registered")
                .isNull();
    }

    @Then("the type is regenerated and registered as before")
    public void theTypeIsRegeneratedAndRegisteredAsBefore() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.TypeRedefined.class,
                redefined -> assertThat(redefined.name()).isEqualTo("Person"));
    }

    @Then("the confirmation names the snippet it replaced")
    public void theConfirmationNamesTheSnippetItReplaced() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.TypeRedefined.class,
                redefined -> assertThat(redefined.previousSnippetId())
                        .as("the id of the snippet being superseded")
                        .isNotEqualTo(redefined.snippetId()));
    }
}
