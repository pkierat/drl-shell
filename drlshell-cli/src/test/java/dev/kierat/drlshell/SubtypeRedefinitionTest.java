package dev.kierat.drlshell;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * A declared subtype whose name the engine happens to reach before its supertype's fails the
 * in-place update of any genuine redefinition, and used to leave two classes of one name behind.
 * {@code Base}/{@code Person} is such a pair, and so is {@code Named}/{@code Person} when
 * {@code Person} is redeclared to extend a {@code Named} declared after it.
 */
class SubtypeRedefinitionTest {

    private final Shell shell = new Shell();

    @AfterEach
    void close() {
        shell.close();
    }

    @Test
    @DisplayName("a type redeclared to extend one declared after it is redefined, and the session stays usable")
    void aTypeCanBeRedeclaredToExtendALaterOne() {
        shell.execute("declare Person\n    name : String\n    age : int\nend");
        shell.execute("declare Named\n    name : String\nend");
        shell.execute("rule \"named\"\nwhen\n    Named()\nthen\nend");

        Outcome outcome = shell.execute("declare Person extends Named\n    age : int\nend").orElseThrow();

        assertThat(outcome).isInstanceOf(Outcome.TypeRedefined.class);
        assertThat(shell.execute("/insert Person(name = \"Ann\", age = 30)").orElseThrow())
                .isInstanceOf(Outcome.Inserted.class);
        assertThat(shell.execute("/fire").orElseThrow()).isInstanceOfSatisfying(Outcome.RulesFired.class,
                fired -> assertThat(fired.total()).as("a Person is a Named now").isEqualTo(1));
    }

    @Test
    @DisplayName("redefining an unrelated type with a subtype present keeps every fact, its id and its values")
    void anUnrelatedRedefinitionKeepsEveryFact() {
        declareBaseAndPerson();
        shell.execute("declare Order\n    total : int\nend");
        shell.execute("rule \"any\"\nwhen\n    Object()\nthen\nend");
        shell.execute("/insert Person(name = \"Ann\", age = 30)");
        shell.execute("/insert Order(total = 9)");
        StringBuilder classpath = new StringBuilder("classpath");
        shell.ruleBase().session().insert(classpath);
        shell.execute("/fire");

        Outcome outcome = shell.execute("declare Order\n    total : long\nend").orElseThrow();

        assertThat(outcome).isInstanceOfSatisfying(Outcome.WorkingMemoryRefreshed.class, refreshed -> {
            assertThat(refreshed.refiredEligibleCount()).isEqualTo(3);
            assertThat(refreshed.inner()).isInstanceOfSatisfying(Outcome.TypeRedefined.class, redefined -> {
                assertThat(redefined.kept()).isEqualTo(2);
                assertThat(redefined.retracted()).isEmpty();
            });
        });
        assertThat(rows()).extracting(row -> row.handleId() + " " + row.typeName() + " " + row.fields())
                .startsWith(
                        "1 Person [FieldValue[name=name, value=\"Ann\"], FieldValue[name=age, value=30]]",
                        "2 Order [FieldValue[name=total, value=9]]");
        assertThat(shell.ruleBase().session().getObjects()).as("the classpath fact, the same object")
                .anySatisfy(object -> assertThat(object).isSameAs(classpath));
        assertThat(shell.execute("/fire").orElseThrow()).isInstanceOfSatisfying(Outcome.RulesFired.class,
                fired -> assertThat(fired.total()).isEqualTo(3));
        assertThat(shell.execute("/insert Person(name = \"Bob\", age = 40)").orElseThrow())
                .isInstanceOf(Outcome.Inserted.class);
    }

    @Test
    @DisplayName("an id a rule retracted before such a redefinition reads as belonging to a working memory that is gone")
    void anOrphanedIdIsReportedStale() {
        declareBaseAndPerson();
        shell.execute("declare Order\n    total : int\nend");
        shell.execute("rule \"retire\"\nwhen\n    $p : Person(age < 0)\nthen\n    delete($p);\nend");
        shell.ruleBase().session().insert(new StringBuilder("classpath"));
        shell.execute("/facts");
        shell.execute("/insert Person(name = \"Old\", age = -1)");
        shell.execute("/fire");

        shell.execute("declare Order\n    total : long\nend");

        assertThat(shell.execute("/facts $2").orElseThrow()).isInstanceOf(Outcome.StaleReference.class);
        assertThat(shell.execute("/facts $1").orElseThrow()).isInstanceOf(Outcome.FactInspected.class);
    }

    @Test
    @DisplayName("an assigned global keeps its value across such a redefinition")
    void anAssignedGlobalKeepsItsValue() {
        declareBaseAndPerson();
        shell.execute("declare Order\n    total : int\nend");
        shell.execute("global java.util.List seen");
        shell.execute("/global seen = new java.util.ArrayList(java.util.List.of(\"kept\"))");

        shell.execute("declare Order\n    total : long\nend");

        assertThat(shell.execute("/globals").orElseThrow()).isInstanceOfSatisfying(Outcome.GlobalsListed.class,
                listed -> assertThat(listed.rows()).singleElement()
                        .satisfies(row -> assertThat(row.renderedValue()).contains("kept")));
    }

    @Test
    @DisplayName("dropping a type with a subtype present leaves the session usable, and its facts retracted")
    void aDropWithASubtypePresentLeavesTheSessionUsable() {
        declareBaseAndPerson();
        shell.execute("declare Order\n    total : int\nend");
        shell.execute("/insert Person(name = \"Ann\", age = 30)");
        shell.execute("/insert Order(total = 9)");

        Outcome dropped = shell.execute("/drop type Order --force").orElseThrow();

        assertThat(dropped).isInstanceOf(Outcome.Dropped.class);
        assertThat(rows()).extracting(Outcome.FactRow::typeName).containsExactly("Person");
        assertThat(shell.execute("/insert Person(name = \"Bob\", age = 40)").orElseThrow())
                .isInstanceOf(Outcome.Inserted.class);
    }

    // A pair whose subtype the engine reaches first.
    private void declareBaseAndPerson() {
        shell.execute("declare Base\n    name : String\nend");
        shell.execute("declare Person extends Base\n    age : int\nend");
    }

    private List<Outcome.FactRow> rows() {
        return ((Outcome.FactsListed) shell.execute("/facts").orElseThrow()).rows();
    }
}
