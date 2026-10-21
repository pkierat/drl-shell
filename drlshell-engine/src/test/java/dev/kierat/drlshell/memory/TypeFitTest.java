package dev.kierat.drlshell.memory;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import dev.kierat.drlshell.memory.TypeFit.Definition;
import dev.kierat.drlshell.memory.TypeFit.Field;
import dev.kierat.drlshell.memory.TypeFit.Verdict;

/**
 * Whether a declared type's facts survive its redefinition with no value invented or lost, judged
 * from the two definitions alone. No engine is involved: the generated classes of a declared type
 * before and after a redefinition are stood in for by two unrelated classes per type, which is
 * what a regeneration produces.
 */
class TypeFitTest {

    // Before and after a redefinition, one pair per declared type.
    private static final class PersonBefore {
    }

    private static final class PersonAfter {
    }

    private static final class PersonIdBefore {
    }

    private static final class PersonIdAfter {
    }

    private static final class OrderBefore {
    }

    private static final class OrderAfter {
    }

    @Test
    @DisplayName("the same fields in another order fit")
    void reorderedFieldsFit() {
        Map<String, Verdict> verdicts = TypeFit.of(
                List.of(person(PersonBefore.class, field("name", String.class), field("age", int.class))),
                List.of(person(PersonAfter.class, field("age", int.class), field("name", String.class))));

        assertThat(verdicts).containsEntry("Person", new Verdict.Fits());
    }

    @ParameterizedTest(name = "{0} to {1}")
    @DisplayName("a widening that keeps every value fits")
    @CsvSource({
        "byte, short", "byte, int", "byte, long", "byte, float", "byte, double",
        "short, int", "short, long", "short, float", "short, double",
        "char, int", "char, long", "char, float", "char, double",
        "int, long", "int, double",
        "float, double",
    })
    void aLosslessWideningFits(String from, String to) {
        assertThat(retype(primitive(from), primitive(to))).isEqualTo(new Verdict.Fits());
    }

    @ParameterizedTest(name = "{0} to {1}")
    @DisplayName("a widening Java allows but that rounds a value does not fit")
    @CsvSource({"int, float", "long, float", "long, double"})
    void aRoundingWideningDoesNotFit(String from, String to) {
        assertThat(retype(primitive(from), primitive(to)))
                .isEqualTo(new Verdict.DoesNotFit("field 'value' changed from " + from + " to " + to));
    }

    @ParameterizedTest(name = "{0} to {1}")
    @DisplayName("a narrowing does not fit")
    @CsvSource({"long, int", "double, float", "int, short", "int, char", "char, short", "short, char"})
    void aNarrowingDoesNotFit(String from, String to) {
        assertThat(retype(primitive(from), primitive(to))).isInstanceOf(Verdict.DoesNotFit.class);
    }

    @Test
    @DisplayName("the same type fits")
    void theSameTypeFits() {
        assertThat(retype(String.class, String.class)).isEqualTo(new Verdict.Fits());
    }

    @Test
    @DisplayName("a primitive's own box fits")
    void boxingFits() {
        assertThat(retype(int.class, Integer.class)).isEqualTo(new Verdict.Fits());
        assertThat(retype(boolean.class, Boolean.class)).isEqualTo(new Verdict.Fits());
    }

    @Test
    @DisplayName("unboxing does not fit, since a null would become a zero the author never wrote")
    void unboxingDoesNotFit() {
        assertThat(retype(Integer.class, int.class))
                .isEqualTo(new Verdict.DoesNotFit("field 'value' changed from Integer to int"));
    }

    @Test
    @DisplayName("another primitive's box does not fit")
    void anotherBoxDoesNotFit() {
        assertThat(retype(int.class, Long.class)).isInstanceOf(Verdict.DoesNotFit.class);
    }

    @Test
    @DisplayName("a supertype fits")
    void aSupertypeFits() {
        assertThat(retype(String.class, Object.class)).isEqualTo(new Verdict.Fits());
        assertThat(retype(Integer.class, Number.class)).isEqualTo(new Verdict.Fits());
    }

    @Test
    @DisplayName("a subtype does not fit")
    void aSubtypeDoesNotFit() {
        assertThat(retype(Object.class, String.class))
                .isEqualTo(new Verdict.DoesNotFit("field 'value' changed from Object to String"));
    }

    @Test
    @DisplayName("a primitive to Object is not one of the four fitting changes")
    void aPrimitiveToObjectDoesNotFit() {
        assertThat(retype(int.class, Object.class)).isInstanceOf(Verdict.DoesNotFit.class);
    }

    @Test
    @DisplayName("a gained field does not fit, whatever its type")
    void aGainedFieldDoesNotFit() {
        Map<String, Verdict> verdicts = TypeFit.of(
                List.of(person(PersonBefore.class, field("name", String.class))),
                List.of(person(PersonAfter.class, field("name", String.class), field("email", String.class))));

        assertThat(verdicts).containsEntry("Person", new Verdict.DoesNotFit("field 'email' added"));
    }

    @Test
    @DisplayName("a lost field does not fit")
    void aLostFieldDoesNotFit() {
        Map<String, Verdict> verdicts = TypeFit.of(
                List.of(person(PersonBefore.class, field("name", String.class), field("age", int.class))),
                List.of(person(PersonAfter.class, field("name", String.class))));

        assertThat(verdicts).containsEntry("Person", new Verdict.DoesNotFit("field 'age' removed"));
    }

    @Test
    @DisplayName("a renamed field is a lost field and a gained one")
    void aRenamedFieldDoesNotFit() {
        Map<String, Verdict> verdicts = TypeFit.of(
                List.of(person(PersonBefore.class, field("name", String.class))),
                List.of(person(PersonAfter.class, field("fullName", String.class))));

        assertThat(verdicts.get("Person")).isInstanceOf(Verdict.DoesNotFit.class);
    }

    @Test
    @DisplayName("an inherited field counts like the type's own, so moving a field into a supertype fits")
    void inheritedFieldsAreJudgedLikeOwnOnes() {
        // getFields() lists inherited fields first; a supertype change reaches TypeFit only as a
        // change in that list.
        Map<String, Verdict> verdicts = TypeFit.of(
                List.of(person(PersonBefore.class, field("name", String.class), field("age", int.class))),
                List.of(person(PersonAfter.class, field("name", String.class), field("age", long.class))));

        assertThat(verdicts).containsEntry("Person", new Verdict.Fits());
    }

    @Test
    @DisplayName("a type the redefinition did not change fits")
    void anUnchangedTypeFits() {
        Map<String, Verdict> verdicts = TypeFit.of(
                List.of(person(PersonBefore.class, field("name", String.class)),
                        new Definition("Order", OrderBefore.class, List.of(field("total", double.class)))),
                List.of(person(PersonAfter.class, field("name", String.class), field("email", String.class)),
                        new Definition("Order", OrderAfter.class, List.of(field("total", double.class)))));

        assertThat(verdicts).containsEntry("Order", new Verdict.Fits())
                .containsEntry("Person", new Verdict.DoesNotFit("field 'email' added"));
    }

    @Test
    @DisplayName("a type gone after the redefinition does not fit, and one only after it is not judged")
    void aGoneTypeDoesNotFitAndANewOneIsNotJudged() {
        Map<String, Verdict> verdicts = TypeFit.of(
                List.of(person(PersonBefore.class, field("name", String.class))),
                List.of(new Definition("Order", OrderAfter.class, List.of(field("total", double.class)))));

        assertThat(verdicts).containsOnlyKeys("Person")
                .containsEntry("Person", new Verdict.DoesNotFit("type no longer declared"));
    }

    @Test
    @DisplayName("a field of a declared type fits when that type fits")
    void aDeclaredTypeFieldFitsWhenItsTypeFits() {
        Map<String, Verdict> verdicts = TypeFit.of(
                List.of(person(PersonBefore.class, field("id", PersonIdBefore.class)),
                        personId(PersonIdBefore.class, field("value", int.class))),
                List.of(person(PersonAfter.class, field("id", PersonIdAfter.class)),
                        personId(PersonIdAfter.class, field("value", long.class))));

        assertThat(verdicts).containsEntry("Person", new Verdict.Fits())
                .containsEntry("PersonId", new Verdict.Fits());
    }

    @Test
    @DisplayName("a field of a declared type does not fit when that type does not")
    void aDeclaredTypeFieldDoesNotFitWhenItsTypeDoesNot() {
        Map<String, Verdict> verdicts = TypeFit.of(
                List.of(person(PersonBefore.class, field("id", PersonIdBefore.class)),
                        personId(PersonIdBefore.class, field("value", long.class))),
                List.of(person(PersonAfter.class, field("id", PersonIdAfter.class)),
                        personId(PersonIdAfter.class, field("value", int.class))));

        assertThat(verdicts)
                .containsEntry("PersonId", new Verdict.DoesNotFit("field 'value' changed from long to int"))
                .containsEntry("Person", new Verdict.DoesNotFit("field 'id' holds PersonId, which does not fit"));
    }

    @Test
    @DisplayName("a field of a declared type widened to Object fits when that type fits")
    void aDeclaredTypeFieldWidenedToObjectFits() {
        Map<String, Verdict> verdicts = TypeFit.of(
                List.of(person(PersonBefore.class, field("id", PersonIdBefore.class)),
                        personId(PersonIdBefore.class, field("value", int.class))),
                List.of(person(PersonAfter.class, field("id", Object.class)),
                        personId(PersonIdAfter.class, field("value", int.class))));

        assertThat(verdicts).containsEntry("Person", new Verdict.Fits());
    }

    @Test
    @DisplayName("a field of a declared type retyped to another declared type does not fit")
    void aDeclaredTypeFieldRetypedToAnotherDeclaredTypeDoesNotFit() {
        Map<String, Verdict> verdicts = TypeFit.of(
                List.of(person(PersonBefore.class, field("id", PersonIdBefore.class)),
                        personId(PersonIdBefore.class, field("value", int.class)),
                        new Definition("Order", OrderBefore.class, List.of())),
                List.of(person(PersonAfter.class, field("id", OrderAfter.class)),
                        personId(PersonIdAfter.class, field("value", int.class)),
                        new Definition("Order", OrderAfter.class, List.of())));

        assertThat(verdicts).containsEntry("Person",
                new Verdict.DoesNotFit("field 'id' changed from PersonId to Order"));
    }

    @Test
    @DisplayName("two types that refer to each other fit when both do")
    void aCycleFitsWhenEveryTypeInItFits() {
        Map<String, Verdict> verdicts = TypeFit.of(
                List.of(person(PersonBefore.class, field("id", PersonIdBefore.class)),
                        personId(PersonIdBefore.class, field("owner", PersonBefore.class))),
                List.of(person(PersonAfter.class, field("id", PersonIdAfter.class)),
                        personId(PersonIdAfter.class, field("owner", PersonAfter.class))));

        assertThat(verdicts).containsEntry("Person", new Verdict.Fits())
                .containsEntry("PersonId", new Verdict.Fits());
    }

    @Test
    @DisplayName("a misfit anywhere in a cycle costs every type in it")
    void aMisfitInACycleCostsTheWholeCycle() {
        Map<String, Verdict> verdicts = TypeFit.of(
                List.of(person(PersonBefore.class, field("id", PersonIdBefore.class), field("age", long.class)),
                        personId(PersonIdBefore.class, field("owner", PersonBefore.class))),
                List.of(person(PersonAfter.class, field("id", PersonIdAfter.class), field("age", int.class)),
                        personId(PersonIdAfter.class, field("owner", PersonAfter.class))));

        assertThat(verdicts)
                .containsEntry("Person", new Verdict.DoesNotFit("field 'age' changed from long to int"))
                .containsEntry("PersonId", new Verdict.DoesNotFit("field 'owner' holds Person, which does not fit"));
    }

    @Test
    @DisplayName("a declared value held in a field of another type costs the holder when its type does not fit")
    void aValueHeldThroughAnObjectFieldIsADependency() {
        Map<String, Verdict> verdicts = TypeFit.of(
                List.of(person(PersonBefore.class, field("id", Object.class)),
                        personId(PersonIdBefore.class, field("value", long.class))),
                List.of(person(PersonAfter.class, field("id", Object.class)),
                        personId(PersonIdAfter.class, field("value", int.class))),
                List.of(new TypeFit.Held("Person", "id", "PersonId", false)));

        assertThat(verdicts).containsEntry("Person",
                new Verdict.DoesNotFit("field 'id' holds PersonId, which does not fit"));
    }

    @Test
    @DisplayName("a declared value held in a field of another type costs nothing when its type fits")
    void aValueHeldThroughAnObjectFieldOfAFittingTypeFits() {
        Map<String, Verdict> verdicts = TypeFit.of(
                List.of(person(PersonBefore.class, field("id", Object.class)),
                        personId(PersonIdBefore.class, field("value", int.class))),
                List.of(person(PersonAfter.class, field("id", Object.class)),
                        personId(PersonIdAfter.class, field("value", long.class))),
                List.of(new TypeFit.Held("Person", "id", "PersonId", false)));

        assertThat(verdicts).containsEntry("Person", new Verdict.Fits());
    }

    @Test
    @DisplayName("a declared value held inside a collection costs the holder, even when its type fits")
    void aValueInsideAContainerDoesNotFit() {
        Map<String, Verdict> verdicts = TypeFit.of(
                List.of(person(PersonBefore.class, field("ids", List.class)),
                        personId(PersonIdBefore.class, field("value", int.class))),
                List.of(person(PersonAfter.class, field("ids", List.class)),
                        personId(PersonIdAfter.class, field("value", int.class))),
                List.of(new TypeFit.Held("Person", "ids", "PersonId", true)));

        assertThat(verdicts)
                .containsEntry("PersonId", new Verdict.Fits())
                .containsEntry("Person", new Verdict.DoesNotFit("field 'ids' holds PersonId inside a collection"));
    }

    private static Verdict retype(Class<?> from, Class<?> to) {
        return TypeFit.of(
                List.of(new Definition("Holder", PersonBefore.class, List.of(field("value", from)))),
                List.of(new Definition("Holder", PersonAfter.class, List.of(field("value", to)))))
                .get("Holder");
    }

    private static Definition person(Class<?> factClass, Field... fields) {
        return new Definition("Person", factClass, List.of(fields));
    }

    private static Definition personId(Class<?> factClass, Field... fields) {
        return new Definition("PersonId", factClass, List.of(fields));
    }

    private static Field field(String name, Class<?> type) {
        return new Field(name, type);
    }

    private static Class<?> primitive(String name) {
        return switch (name) {
            case "byte" -> byte.class;
            case "short" -> short.class;
            case "char" -> char.class;
            case "int" -> int.class;
            case "long" -> long.class;
            case "float" -> float.class;
            case "double" -> double.class;
            default -> throw new IllegalArgumentException(name);
        };
    }
}
