package dev.kierat.drlshell.command;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

import dev.kierat.drlshell.spi.FactRef;
import dev.kierat.drlshell.spi.FactSnapshot;

/**
 * {@code T-5} of {@code docs/tasks/M18/us-42-us-43.adoc}: the shell-owned filter {@code Q-3}
 * obliges for {@code /facts <pattern>} against a session with no local rule base - one type,
 * {@code AND}-only field constraints, six operators, this shell's own coercion.
 */
class ReducedPatternFilterTest {

    private static FactSnapshot person(int id, String name, int age) {
        return new FactSnapshot(new FactRef(id, 0), "Person", List.of(
                new FactSnapshot.Field("name", "String", "\"" + name + "\""),
                new FactSnapshot.Field("age", "int", String.valueOf(age))));
    }

    @Test
    void parsesTheTypeNameAndEveryConstraint() {
        ReducedPatternFilter.Parsed parsed = ReducedPatternFilter.parse("Person(name == \"Ann\", age > 18)");

        assertThat(parsed).isInstanceOfSatisfying(ReducedPatternFilter.Parsed.Ok.class, ok -> {
            assertThat(ok.typeName()).isEqualTo("Person");
            assertThat(ok.constraints()).containsExactly(
                    new ReducedPatternFilter.Constraint("name", ReducedPatternFilter.Operator.EQ, "\"Ann\""),
                    new ReducedPatternFilter.Constraint("age", ReducedPatternFilter.Operator.GT, "18"));
        });
    }

    @Test
    void aBareAssignmentIsInvalidNotSilentlyAccepted() {
        ReducedPatternFilter.Parsed parsed = ReducedPatternFilter.parse("Person(name = \"Ann\")");

        assertThat(parsed).isInstanceOf(ReducedPatternFilter.Parsed.Invalid.class);
    }

    @Test
    void aJoinAcrossTwoPatternsIsInvalid() {
        ReducedPatternFilter.Parsed parsed = ReducedPatternFilter.parse("Person(age > 18) and Order()");

        assertThat(parsed).isInstanceOf(ReducedPatternFilter.Parsed.Invalid.class);
    }

    @Test
    void equalityComparesTheExactRenderedText() {
        FactSnapshot ann = person(1, "Ann", 30);
        List<ReducedPatternFilter.Constraint> constraints =
                List.of(new ReducedPatternFilter.Constraint("name", ReducedPatternFilter.Operator.EQ, "\"Ann\""));

        assertThat(ReducedPatternFilter.matches(ann, constraints)).isTrue();
    }

    @Test
    void inequalityExcludesTheMatchingValue() {
        FactSnapshot ann = person(1, "Ann", 30);
        List<ReducedPatternFilter.Constraint> constraints =
                List.of(new ReducedPatternFilter.Constraint("name", ReducedPatternFilter.Operator.NE, "\"Ann\""));

        assertThat(ReducedPatternFilter.matches(ann, constraints)).isFalse();
    }

    @Test
    void orderingCoercesBothSidesToNumbersWhenBothParse() {
        FactSnapshot young = person(1, "Bob", 12);
        FactSnapshot old = person(2, "Cid", 40);
        List<ReducedPatternFilter.Constraint> constraints =
                List.of(new ReducedPatternFilter.Constraint("age", ReducedPatternFilter.Operator.GT, "18"));

        assertThat(ReducedPatternFilter.matches(young, constraints)).isFalse();
        assertThat(ReducedPatternFilter.matches(old, constraints)).isTrue();
    }

    @Test
    void multipleConstraintsCombineWithAnd() {
        FactSnapshot ann = person(1, "Ann", 30);
        List<ReducedPatternFilter.Constraint> constraints = List.of(
                new ReducedPatternFilter.Constraint("name", ReducedPatternFilter.Operator.EQ, "\"Ann\""),
                new ReducedPatternFilter.Constraint("age", ReducedPatternFilter.Operator.LT, "18"));

        assertThat(ReducedPatternFilter.matches(ann, constraints))
                .as("name matches but age does not - AND means both must hold")
                .isFalse();
    }

    @Test
    void aFieldTheSnapshotDoesNotCarryNeverMatches() {
        FactSnapshot ann = person(1, "Ann", 30);
        List<ReducedPatternFilter.Constraint> constraints =
                List.of(new ReducedPatternFilter.Constraint("nickname", ReducedPatternFilter.Operator.EQ, "\"A\""));

        assertThat(ReducedPatternFilter.matches(ann, constraints)).isFalse();
    }

    @Test
    void lessOrEqualAndGreaterOrEqualAreDistinctFromTheirStrictForms() {
        FactSnapshot exactly18 = person(1, "Ann", 18);
        List<ReducedPatternFilter.Constraint> strict =
                List.of(new ReducedPatternFilter.Constraint("age", ReducedPatternFilter.Operator.GT, "18"));
        List<ReducedPatternFilter.Constraint> inclusive =
                List.of(new ReducedPatternFilter.Constraint("age", ReducedPatternFilter.Operator.GE, "18"));

        assertThat(ReducedPatternFilter.matches(exactly18, strict)).isFalse();
        assertThat(ReducedPatternFilter.matches(exactly18, inclusive)).isTrue();
    }
}
