package dev.kierat.drlshell;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.kie.api.definition.type.FactType;
import org.kie.api.runtime.rule.FactHandle;

/**
 * A redefinition keeps the facts of every type they still fit, under the ids they had, and costs
 * only the facts of a type they do not, which are retracted and listed as before.
 */
class KeepFactsAcrossRedefinitionTest {

    private final Shell shell = new Shell();

    @AfterEach
    void close() {
        shell.close();
    }

    @Test
    @DisplayName("a redefinition that fits keeps every fact, its values and its id, matched by the rules")
    void aFittingRedefinitionKeepsItsFacts() {
        declarePerson();
        shell.execute("""
                rule "adult"
                when
                    $p : Person(age >= 18)
                then
                end
                """);
        shell.execute("/insert Person(name = \"Ann\", age = 30)");
        shell.execute("/insert Person(name = \"Bob\", age = 12)");
        shell.execute("/fire");

        Outcome outcome = shell.execute("""
                declare Person
                    age  : long
                    name : String
                end
                """).orElseThrow();

        assertThat(typeRedefined(outcome)).satisfies(
                redefined -> assertThat(redefined.retracted()).isEmpty());
        assertThat(rows()).extracting(Outcome.FactRow::handleId).containsExactly(1, 2);
        assertThat(rows()).first().satisfies(ann -> assertThat(ann.fields())
                .containsExactly(new Outcome.FieldValue("age", "30"), new Outcome.FieldValue("name", "\"Ann\"")));
        assertThat(shell.execute("/fire").orElseThrow()).isInstanceOfSatisfying(Outcome.RulesFired.class,
                fired -> assertThat(fired.total()).as("Ann, matched under the new definition").isEqualTo(1));
        assertThat(shell.execute("/delete $1").orElseThrow())
                .as("the kept id still addresses the kept fact")
                .isInstanceOf(Outcome.Retracted.class);
    }

    @Test
    @DisplayName("a redefinition that does not fit retracts and lists that type's facts and releases their ids")
    void aMisfitCostsThatTypesFacts() {
        declarePerson();
        shell.execute("/insert Person(name = \"Ann\", age = 30)");

        Outcome outcome = shell.execute("""
                declare Person
                    name  : String
                    age   : int
                    email : String
                end
                """).orElseThrow();

        assertThat(outcome).isInstanceOfSatisfying(Outcome.TypeRedefined.class,
                redefined -> assertThat(redefined.retracted()).singleElement()
                        .satisfies(row -> assertThat(row.fields()).extracting(Outcome.FieldValue::value)
                                .containsExactly("\"Ann\"", "30")));
        assertThat(shell.ruleBase().session().getFactCount()).isZero();
        assertThat(shell.execute("/delete $1").orElseThrow()).isNotInstanceOf(Outcome.Retracted.class);
    }

    @Test
    @DisplayName("a type the author did not change keeps its facts, whether or not the changed type fits")
    void anUnchangedTypeKeepsItsFacts() {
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

        assertThat(typeRedefined(outcome)).satisfies(
                redefined -> assertThat(redefined.retracted()).extracting(Outcome.FactRow::typeName)
                        .containsExactly("Person"));
        assertThat(rows()).singleElement().satisfies(order -> {
            assertThat(order.handleId()).isEqualTo(2);
            assertThat(order.typeName()).isEqualTo("Order");
            assertThat(order.fields()).containsExactly(new Outcome.FieldValue("total", "9.99"));
        });
    }

    @Test
    @DisplayName("a fact holding a value of a type that does not fit is retracted with it")
    void aValueOfAMisfitTypeCostsItsHolder() {
        shell.execute("declare PersonId\n    value : long\nend");
        shell.execute("declare Person\n    name : String\n    id : PersonId\nend");
        shell.execute("declare Order\n    total : double\nend");
        shell.execute("/insert Person(name = \"Ann\", id = new PersonId(7))");
        shell.execute("/insert Order(total = 9.99)");

        Outcome outcome = shell.execute("declare PersonId\n    value : int\nend").orElseThrow();

        assertThat(typeRedefined(outcome)).satisfies(
                redefined -> assertThat(redefined.retracted()).extracting(Outcome.FactRow::typeName)
                        .containsExactly("Person"));
        assertThat(rows()).extracting(Outcome.FactRow::typeName).containsExactly("Order");
    }

    @Test
    @DisplayName("a fact holding a fitting declared value keeps it, rebuilt, and the rule sees through it")
    void aFittingHeldValueIsRebuilt() {
        shell.execute("declare PersonId\n    value : int\nend");
        shell.execute("declare Person\n    name : String\n    id : PersonId\nend");
        shell.execute("""
                rule "seven"
                when
                    Person(id.value == 7)
                then
                end
                """);
        shell.execute("/insert Person(name = \"Ann\", id = new PersonId(7))");
        shell.execute("/fire");

        shell.execute("declare PersonId\n    value : long\nend");

        assertThat(rows()).singleElement().satisfies(ann -> assertThat(ann.handleId()).isEqualTo(1));
        assertThat(shell.execute("/fire").orElseThrow()).isInstanceOfSatisfying(Outcome.RulesFired.class,
                fired -> assertThat(fired.total()).isEqualTo(1));
    }

    @Test
    @DisplayName("a fact holding a declared value inside a collection is retracted, though that type fits")
    void aDeclaredValueInsideACollectionCostsItsHolder() throws Exception {
        declarePerson();
        shell.execute("declare Team\n    members : java.util.List\nend");
        FactType person = shell.ruleBase().factType("Person").orElseThrow();
        FactType team = shell.ruleBase().factType("Team").orElseThrow();
        Object ann = person.newInstance();
        person.set(ann, "name", "Ann");
        Object crew = team.newInstance();
        team.set(crew, "members", List.of(ann));
        shell.ruleBase().session().insert(crew);
        shell.execute("/insert Person(name = \"Bob\", age = 12)");

        Outcome outcome = shell.execute("declare Person\n    age : long\n    name : String\nend").orElseThrow();

        assertThat(typeRedefined(outcome)).satisfies(
                redefined -> assertThat(redefined.retracted()).extracting(Outcome.FactRow::typeName)
                        .containsExactly("Team"));
        assertThat(rows()).extracting(Outcome.FactRow::typeName).containsExactly("Person");
    }

    @Test
    @DisplayName("a classpath-type fact is untouched, the same object it was")
    void aClasspathFactIsUntouched() {
        declarePerson();
        String text = "kept";
        FactHandle handle = shell.ruleBase().session().insert(text);

        shell.execute("declare Person\n    name : String\n    age : int\n    email : String\nend");

        assertThat(shell.ruleBase().session().getObject(handle)).isSameAs(text);
    }

    @Test
    @DisplayName("a genuine change reports the facts it kept, and every live fact as re-armed")
    void aGenuineChangeReportsEveryLiveFact() {
        declarePerson();
        shell.execute("/insert Person(name = \"Ann\", age = 30)");
        shell.execute("/insert Person(name = \"Bob\", age = 12)");
        shell.ruleBase().session().insert("classpath");

        Outcome outcome = shell.execute("declare Person\n    age : long\n    name : String\nend").orElseThrow();

        assertThat(outcome).isInstanceOfSatisfying(Outcome.WorkingMemoryRefreshed.class, refreshed -> {
            assertThat(refreshed.reason()).isEqualTo(Outcome.WorkingMemoryRefreshed.Reason.REDEFINITION);
            assertThat(refreshed.refiredEligibleCount()).as("both kept, and the classpath fact").isEqualTo(3);
            assertThat(refreshed.inner()).isInstanceOfSatisfying(Outcome.TypeRedefined.class,
                    redefined -> assertThat(redefined.kept()).isEqualTo(2));
        });
    }

    @Test
    @DisplayName("a genuine change that keeps nothing still reports the classpath facts it re-armed")
    void aGenuineChangeThatKeepsNothingReportsTheClasspathFacts() {
        declarePerson();
        shell.execute("/insert Person(name = \"Ann\", age = 30)");
        shell.ruleBase().session().insert("classpath");

        Outcome outcome = shell.execute(
                "declare Person\n    name : String\n    age : int\n    email : String\nend").orElseThrow();

        assertThat(outcome).isInstanceOfSatisfying(Outcome.WorkingMemoryRefreshed.class, refreshed -> {
            assertThat(refreshed.refiredEligibleCount()).isEqualTo(1);
            assertThat(refreshed.inner()).isInstanceOfSatisfying(Outcome.TypeRedefined.class, redefined -> {
                assertThat(redefined.kept()).isZero();
                assertThat(redefined.retracted()).hasSize(1);
            });
        });
    }

    @Test
    @DisplayName("a redefinition that leaves no fact live reports exactly as before")
    void aRedefinitionLeavingNothingLiveIsUnwrapped() {
        declarePerson();
        shell.execute("/insert Person(name = \"Ann\", age = 30)");

        Outcome outcome = shell.execute(
                "declare Person\n    name : String\n    age : int\n    email : String\nend").orElseThrow();

        assertThat(outcome).isInstanceOfSatisfying(Outcome.TypeRedefined.class,
                redefined -> assertThat(redefined.kept()).isZero());
    }

    @Test
    @DisplayName("an identical redeclaration re-arms only the facts it kept, and the agenda agrees")
    void anIdenticalRedeclarationCountsOnlyWhatItKept() {
        declarePerson();
        shell.execute("""
                rule "any"
                when
                    $o : Object()
                then
                end
                """);
        shell.execute("/insert Person(name = \"Ann\", age = 30)");
        shell.ruleBase().session().insert("classpath");
        shell.execute("/fire");

        Outcome outcome = shell.execute("""
                declare Person
                    name : String
                    age  : int
                end
                """).orElseThrow();

        assertThat(outcome).isInstanceOfSatisfying(Outcome.WorkingMemoryRefreshed.class,
                refreshed -> assertThat(refreshed.refiredEligibleCount()).isEqualTo(1));
        assertThat(shell.execute("/fire").orElseThrow()).isInstanceOfSatisfying(Outcome.RulesFired.class,
                fired -> assertThat(fired.total()).as("Ann, re-inserted; the classpath fact is not re-armed")
                        .isEqualTo(1));
    }

    @Test
    @DisplayName("an identical redeclaration with only a classpath fact live reports no refresh, and fires nothing")
    void anIdenticalRedeclarationWithNothingKeptIsUnwrapped() {
        declarePerson();
        shell.execute("""
                rule "any"
                when
                    $o : String()
                then
                end
                """);
        shell.ruleBase().session().insert("classpath");
        shell.execute("/fire");

        Outcome outcome = shell.execute("""
                declare Person
                    name : String
                    age  : int
                end
                """).orElseThrow();

        assertThat(outcome).isInstanceOf(Outcome.TypeRedefined.class);
        assertThat(shell.execute("/fire").orElseThrow()).isInstanceOfSatisfying(Outcome.RulesFired.class,
                fired -> assertThat(fired.total()).isZero());
    }

    @Test
    @DisplayName("a genuine change's count agrees with what then fires")
    void theReportedCountAgreesWithTheAgenda() {
        declarePerson();
        shell.execute("""
                rule "any"
                when
                    $o : Object()
                then
                end
                """);
        shell.execute("/insert Person(name = \"Ann\", age = 30)");
        shell.ruleBase().session().insert("classpath");
        shell.execute("/fire");

        shell.execute("declare Person\n    age : long\n    name : String\nend");

        assertThat(shell.execute("/fire").orElseThrow()).isInstanceOfSatisfying(Outcome.RulesFired.class,
                fired -> assertThat(fired.total()).isEqualTo(2));
    }

    @Test
    @DisplayName("a redefinition that does not compile touches no fact of any type, nor any id")
    void aRejectedRedefinitionTouchesNothing() {
        declarePerson();
        shell.execute("declare Order\n    total : double\nend");
        shell.execute("""
                rule "any"
                when
                    $o : Object()
                then
                end
                """);
        shell.execute("/insert Person(name = \"Ann\", age = 30)");
        shell.execute("/insert Order(total = 9.99)");
        shell.execute("/insert new dev.kierat.drlshell.fixtures.PersonRecord(\"Rec\", 5)");
        List<Outcome.FactRow> before = rows();

        Outcome outcome = shell.execute("""
                declare Person
                    name : String
                    age  : NoSuchType
                end
                """).orElseThrow();

        assertThat(outcome).isExactlyInstanceOf(Outcome.Rejected.class);
        assertThat(rows()).isEqualTo(before);
        assertThat(shell.execute("/fire").orElseThrow()).isInstanceOfSatisfying(Outcome.RulesFired.class,
                fired -> assertThat(fired.total()).as("every fact still matched, once").isEqualTo(3));
    }

    @Test
    @DisplayName("when the live build rejects what the trial build accepted, every fact is put back under its id")
    void aDisagreementPutsTheFactsBackUnderTheRestoredDefinitions() {
        liveBuildThatRejectsAGenuineChange();
        List<Outcome.FactRow> before = rows();

        Outcome outcome = shell.execute("declare Person\n    name : String\n    age : long\nend").orElseThrow();

        assertThat(outcome.isFailure()).isTrue();
        assertThat(outcome).isInstanceOfSatisfying(Outcome.WorkingMemoryRefreshed.class, refreshed -> {
            assertThat(refreshed.reason()).isEqualTo(Outcome.WorkingMemoryRefreshed.Reason.REJECTED_REDEFINITION);
            assertThat(refreshed.refiredEligibleCount()).as("every live fact").isEqualTo(4);
            assertThat(refreshed.inner()).isInstanceOfSatisfying(Outcome.TypeRedefinitionFailed.class, failed -> {
                assertThat(failed.retracted()).isEmpty();
                assertThat(failed.kept()).isEqualTo(2);
            });
        });
        assertThat(shell.execute("/types").orElseThrow()).isInstanceOfSatisfying(Outcome.TypesListed.class,
                listed -> assertThat(listed.types()).filteredOn(type -> type.name().equals("Person"))
                        .singleElement().satisfies(type -> assertThat(type.fields())
                                .as("the previous definition, restored").contains(new Outcome.FieldSpec("age", "int"))));
        assertThat(rows()).as("the same ids, the same values").isEqualTo(before);
    }

    @Test
    @DisplayName("after a disagreement the facts put back are matched, and the count agrees with what fires")
    void aDisagreementsFactsAreMatchedAndReArmed() {
        liveBuildThatRejectsAGenuineChange();
        shell.execute("declare Person\n    name : String\n    age : long\nend");
        shell.execute("/delete $4");

        assertThat(shell.execute("/fire").orElseThrow()).isInstanceOfSatisfying(Outcome.RulesFired.class,
                fired -> assertThat(fired.byRule()).containsExactlyInAnyOrder(
                        new Outcome.RuleFiring("seesPerson", 1),
                        new Outcome.RuleFiring("seesOrder", 1),
                        new Outcome.RuleFiring("throws", 1)));
        assertThat(shell.execute("/delete $1").orElseThrow()).isInstanceOf(Outcome.Retracted.class);
    }

    /*
     * The trial build promotes nothing, and the live one re-evaluates every rule over every live
     * fact when a declaration genuinely changes: a rule whose constraint throws over a classpath
     * fact, which the sweep leaves in place, fails only the live build. Ann ($1), an Order ($2)
     * and a record of age 0 ($3) have all fired; the record of age 5 ($4) is the one that throws.
     */
    private void liveBuildThatRejectsAGenuineChange() {
        declarePerson();
        shell.execute("declare Order\n    total : double\nend");
        shell.execute("function int boom(int n) { if (n > 0) { throw new IllegalStateException(\"boom\"); } return n; }");
        shell.execute("""
                rule "throws"
                when
                    $r : dev.kierat.drlshell.fixtures.PersonRecord()
                    eval(boom($r.age()) >= 0)
                then
                end
                """);
        shell.execute("rule \"seesPerson\"\nwhen\n    Person()\nthen\nend");
        shell.execute("rule \"seesOrder\"\nwhen\n    Order()\nthen\nend");
        shell.execute("/insert Person(name = \"Ann\", age = 30)");
        shell.execute("/insert Order(total = 9.99)");
        shell.execute("/insert new dev.kierat.drlshell.fixtures.PersonRecord(\"Zero\", 0)");
        assertThat(shell.execute("/fire").orElseThrow()).isInstanceOf(Outcome.RulesFired.class);
        shell.execute("/insert new dev.kierat.drlshell.fixtures.PersonRecord(\"Rec\", 5)");
    }

    private void declarePerson() {
        shell.execute("""
                declare Person
                    name : String
                    age  : int
                end
                """);
    }

    // A redefinition that leaves facts live is wrapped in the refresh report.
    private static Outcome.TypeRedefined typeRedefined(Outcome outcome) {
        Outcome inner = outcome instanceof Outcome.WorkingMemoryRefreshed refreshed ? refreshed.inner() : outcome;
        assertThat(inner).isInstanceOf(Outcome.TypeRedefined.class);
        return (Outcome.TypeRedefined) inner;
    }

    private List<Outcome.FactRow> rows() {
        return ((Outcome.FactsListed) shell.execute("/facts").orElseThrow()).rows();
    }
}
