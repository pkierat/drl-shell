package dev.kierat.drlshell.memory;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.kie.api.definition.type.FactType;

import dev.kierat.drlshell.Shell;

/**
 * T4/T5 (US-16): {@link FactCodec#constructFromAssignments} - {@code Person(name = "Ann", age =
 * 30)} realized against a declared type, per D-9 - and {@link FactCodec#constructFromExpression}
 * / {@link FactCodec#construct} - {@code new Person("Ann", 30)}, and the shape dispatch between
 * the two notations (D-16). Every target here is a {@code declare}d type; a POJO built through
 * a no-arg constructor and setters is US-06's own scenario (docs/user-stories.adoc US-16 T1),
 * out of scope until an import can resolve one.
 */
class FactCodecTest {

    private final Shell shell = new Shell();
    private final FactCodec codec = new FactCodec(
            name -> Optional.ofNullable(shell.factType(name)),
            () -> shell.factType("Person").getFactClass().getClassLoader());

    @AfterEach
    void closeShell() {
        shell.close();
    }

    @Test
    @DisplayName("T4's own first failing test: named fields construct a Person with both "
            + "fields set")
    void constructsADeclaredTypeFromNamedFields() {
        declarePerson();

        FactConstructionResult result =
                codec.constructFromAssignments("Person", Map.of("name", "\"Ann\"", "age", "30"));

        assertThat(result).isInstanceOfSatisfying(FactConstructionResult.Constructed.class, constructed -> {
            FactType person = shell.factType("Person");
            assertThat(person.get(constructed.fact(), "name")).isEqualTo("Ann");
            assertThat(person.get(constructed.fact(), "age")).isEqualTo(30);
        });
    }

    @Test
    @DisplayName("an unknown type is rejected, naming it, and nothing is constructed")
    void unknownTypeIsRejected() {
        FactConstructionResult result = codec.constructFromAssignments("Ghost", Map.of("x", "1"));

        assertThat(result).isInstanceOfSatisfying(FactConstructionResult.Rejected.class,
                rejected -> assertThat(rejected.message()).contains("Ghost"));
    }

    @Test
    @DisplayName("an unknown field is rejected, naming it and the type, and nothing is constructed")
    void unknownFieldIsRejected() {
        declarePerson();

        FactConstructionResult result =
                codec.constructFromAssignments("Person", Map.of("nickname", "\"Ann\""));

        assertThat(result).isInstanceOfSatisfying(FactConstructionResult.Rejected.class,
                rejected -> assertThat(rejected.message()).contains("Person").contains("nickname"));
    }

    @Test
    @DisplayName("a value expression that fails to evaluate is rejected, naming the field, "
            + "not the whole snippet")
    void aFailingValueExpressionIsRejected() {
        declarePerson();

        FactConstructionResult result =
                codec.constructFromAssignments("Person", Map.of("age", "((("));

        assertThat(result).isInstanceOfSatisfying(FactConstructionResult.Rejected.class,
                rejected -> assertThat(rejected.message()).contains("age"));
    }

    @Test
    @DisplayName("a field validated as unknown before any value is evaluated: an earlier, "
            + "valid field is not enough to construct a half-built fact")
    void fieldValidationHappensBeforeConstruction() {
        declarePerson();

        FactConstructionResult result = codec.constructFromAssignments(
                "Person", Map.of("name", "\"Ann\"", "nickname", "\"Annie\""));

        assertThat(result).isInstanceOf(FactConstructionResult.Rejected.class);
    }

    @Test
    @DisplayName("a value of the wrong type is rejected naming the field, not thrown as a "
            + "ClassCastException (US-16's third rejection trigger)")
    void aWrongTypedValueIsRejectedNamingTheField() {
        declarePerson();

        FactConstructionResult result =
                codec.constructFromAssignments("Person", Map.of("name", "\"Ann\"", "age", "\"thirty\""));

        assertThat(result).isInstanceOfSatisfying(FactConstructionResult.Rejected.class,
                rejected -> assertThat(rejected.message()).contains("age"));
    }

    @Test
    @DisplayName("T5's own first failing test: a Java expression constructs a declared type, "
            + "proving the classloader wiring reaches FactCodec, not just raw MVEL")
    void constructsADeclaredTypeFromAJavaExpression() {
        declarePerson();

        FactConstructionResult result = codec.constructFromExpression("new Person(\"Ann\", 30)");

        assertThat(result).isInstanceOfSatisfying(FactConstructionResult.Constructed.class, constructed -> {
            FactType person = shell.factType("Person");
            assertThat(person.get(constructed.fact(), "name")).isEqualTo("Ann");
            assertThat(person.get(constructed.fact(), "age")).isEqualTo(30);
        });
    }

    @Test
    @DisplayName("a value expression that fails to evaluate is rejected rather than throwing")
    void aFailingExpressionIsRejected() {
        declarePerson();

        FactConstructionResult result = codec.constructFromExpression("((( not valid");

        assertThat(result).isInstanceOf(FactConstructionResult.Rejected.class);
    }

    @Test
    @DisplayName("an expression evaluating to null is rejected, not inserted as a null fact "
            + "(P-6: a null fact would consume a handle id and poison FactHandleRegistry)")
    void anExpressionEvaluatingToNullIsRejected() {
        declarePerson();

        FactConstructionResult result = codec.constructFromExpression("null");

        assertThat(result).isInstanceOfSatisfying(FactConstructionResult.Rejected.class,
                rejected -> assertThat(rejected.message()).contains("null"));
    }

    @Test
    @DisplayName("post-M11 review V3: the null rejection names no command - this method serves "
            + "/insert and /update alike, and /update reached a message saying 'to insert'")
    void theNullRejectionNamesNoCommand() {
        declarePerson();

        FactConstructionResult result = codec.constructFromExpression("null");

        assertThat(result).isInstanceOfSatisfying(FactConstructionResult.Rejected.class,
                rejected -> assertThat(rejected.message())
                        .as("UpdateCommand calls construct() on exactly this path, so a message "
                                + "naming /insert's own operation misreports what the user did")
                        .doesNotContain("insert"));
    }

    @Test
    @DisplayName("an expression yielding null through a longer computation is rejected the same way")
    void anExpressionComputingToNullIsRejected() {
        declarePerson();

        FactConstructionResult result = codec.constructFromExpression("java.util.Optional.empty().orElse(null)");

        assertThat(result).isInstanceOf(FactConstructionResult.Rejected.class);
    }

    @Nested
    @DisplayName("the two notations are told apart by shape (D-16, US-16 task T5)")
    class ShapeDispatch {

        @Test
        @DisplayName("Type(field = value, ...) dispatches to the assignment-list path")
        void assignmentListShapeDispatchesToAssignments() {
            declarePerson();

            FactConstructionResult result = codec.construct("Person(name = \"Ann\", age = 30)");

            assertThat(result).isInstanceOfSatisfying(FactConstructionResult.Constructed.class, constructed -> {
                FactType person = shell.factType("Person");
                assertThat(person.get(constructed.fact(), "name")).isEqualTo("Ann");
                assertThat(person.get(constructed.fact(), "age")).isEqualTo(30);
            });
        }

        @Test
        @DisplayName("new Type(...) dispatches to the Java-expression path")
        void newExpressionDispatchesToExpressionPath() {
            declarePerson();

            FactConstructionResult result = codec.construct("new Person(\"Ann\", 30)");

            assertThat(result).isInstanceOf(FactConstructionResult.Constructed.class);
        }

        @Test
        @DisplayName("a builder chain dispatches to the Java-expression path")
        void builderChainDispatchesToExpressionPath() {
            declarePerson();

            FactConstructionResult result =
                    codec.construct("java.util.List.of(\"A1\", \"A2\")");

            assertThat(result).isInstanceOf(FactConstructionResult.Constructed.class);
        }

        @Test
        @DisplayName("a static factory call dispatches to the Java-expression path")
        void staticFactoryCallDispatchesToExpressionPath() {
            declarePerson();

            FactConstructionResult result = codec.construct("java.util.Optional.of(\"Ann\")");

            assertThat(result).isInstanceOf(FactConstructionResult.Constructed.class);
        }

        @Test
        @DisplayName("a bare, non-'new' constructor-shaped input is rejected, suggesting the "
                + "exact 'new' correction")
        void bareConstructorShapeIsRejectedWithSuggestion() {
            declarePerson();

            FactConstructionResult result = codec.construct("Person(\"Ann\", 30)");

            assertThat(result).isInstanceOfSatisfying(FactConstructionResult.Rejected.class,
                    rejected -> assertThat(rejected.message()).contains("new Person(\"Ann\", 30)"));
        }
    }

    @Nested
    @DisplayName("US-11b T2: a value slot given a comparison (D3)")
    class ComparisonInValueSlot {

        @Test
        @DisplayName("T2's own first failing test: '==' in a value position states that a "
                + "value position takes '=', and suggests the '=' correction")
        void doubleEqualsInValueSlotIsRejectedNamingTheRule() {
            declarePerson();

            FactConstructionResult result = codec.construct("Person(name == \"Ann\")");

            assertThat(result).isInstanceOfSatisfying(FactConstructionResult.Rejected.class, rejected -> {
                assertThat(rejected.message()).contains("==");
                assertThat(rejected.message()).contains("value position");
                assertThat(rejected.message()).contains("name = \"Ann\"");
                // The old, invalid suggestion must be gone, not merely joined by a new one.
                assertThat(rejected.message()).doesNotContain("new Person(name == \"Ann\")");
            });
        }

        @Test
        @DisplayName("a relational operator with no clean '=' equivalent states the rule "
                + "without claiming a suggestion that does not exist")
        void greaterOrEqualInValueSlotIsRejectedWithNoSuggestion() {
            declarePerson();

            FactConstructionResult result = codec.construct("Person(age >= 18)");

            assertThat(result).isInstanceOfSatisfying(FactConstructionResult.Rejected.class, rejected -> {
                assertThat(rejected.message()).contains(">=");
                assertThat(rejected.message()).contains("value position");
                assertThat(rejected.message()).doesNotContain("did you mean");
            });
        }

        @Test
        @DisplayName("a genuine missing-'new' typo with no relational operator keeps today's "
                + "message unchanged - the branch this task adds must not swallow it")
        void bareConstructorShapeStillSuggestsNewUnaffected() {
            declarePerson();

            FactConstructionResult result = codec.construct("Person(\"Ann\", 30)");

            assertThat(result).isInstanceOfSatisfying(FactConstructionResult.Rejected.class,
                    rejected -> assertThat(rejected.message()).contains("new Person(\"Ann\", 30)"));
        }
    }

    @Test
    @DisplayName("C-6: FactCodec resolves the classloader afresh on every call, so a redeclared "
            + "type's new generation is reachable through a Java expression right away")
    void classLoaderIsResolvedAfreshAfterARedeclaration() {
        declarePerson();
        Class<?> before = shell.factType("Person").getFactClass();

        shell.execute("""
                declare Person
                    name  : String
                    age   : int
                    email : String
                end
                """);
        Class<?> after = shell.factType("Person").getFactClass();
        assertThat(after).as("redeclaring regenerates the class (C-6)").isNotSameAs(before);

        FactConstructionResult result = codec.constructFromExpression("new Person(\"Ann\", 30, \"a@x.com\")");

        assertThat(result).isInstanceOfSatisfying(FactConstructionResult.Constructed.class,
                constructed -> assertThat(constructed.fact()).isInstanceOf(after));
    }

    @Nested
    @DisplayName("reading a fact back for rendering (D-16, US-16 task T6)")
    class FieldsOf {

        @Test
        @DisplayName("T6's own first failing test: fieldsOf reads name and age back, in "
                + "declaration order, in the notation /insert accepts")
        void readsFieldsBackInDeclarationOrderAndInsertNotation() {
            declarePerson();
            Object ann = constructedFact("Person", Map.of("name", "\"Ann\"", "age", "30"));

            List<FieldValue> fields = codec.fieldsOf(ann);

            assertThat(fields).containsExactly(
                    new FieldValue("name", "\"Ann\""),
                    new FieldValue("age", "30"));
        }

        @Test
        @DisplayName("a field never assigned renders as the literal text 'null', not an empty "
                + "string or an exception")
        void aNullFieldRendersAsLiteralNull() {
            declarePerson();
            Object ann = constructedFact("Person", Map.of("age", "30"));

            List<FieldValue> fields = codec.fieldsOf(ann);

            assertThat(fields).containsExactly(
                    new FieldValue("name", "null"),
                    new FieldValue("age", "30"));
        }

        @Test
        @DisplayName("a fact with no matching declared type reports no fields, rather than "
                + "throwing - /insert accepts any Java expression's result (task T5), declared "
                + "type or not, and Shell.execute must never throw for it")
        void aFactWithNoMatchingDeclaredTypeReportsNoFieldsRatherThanThrowing() {
            Object notADeclaredType = java.util.List.of("A1", "A2");

            List<FieldValue> fields = codec.fieldsOf(notADeclaredType);

            assertThat(fields).isEmpty();
        }

        @Test
        @DisplayName("a string value's embedded quote is escaped, so the rendering can still "
                + "be pasted back into /insert (D-16's round-trip)")
        void anEmbeddedQuoteIsEscapedInTheRendering() {
            declarePerson();
            Object ann = constructedFact("Person", Map.of("name", "\"She said \\\"hi\\\"\""));

            List<FieldValue> fields = codec.fieldsOf(ann);

            assertThat(fields.get(0)).isEqualTo(new FieldValue("name", "\"She said \\\"hi\\\"\""));
        }

        @Test
        @DisplayName("US-20 T3: a fact left behind by a declare redefinition (C-3, C-6) "
                + "reports no fields rather than throwing ClassCastException")
        void aStaleGenerationFactReportsNoFieldsRatherThanThrowing() {
            declarePerson();
            Object staleAnn = constructedFact("Person", Map.of("name", "\"Ann\"", "age", "30"));

            shell.execute("""
                    declare Person
                        name  : String
                        age   : int
                        email : String
                    end
                    """);

            List<FieldValue> fields = codec.fieldsOf(staleAnn);

            assertThat(fields).isEmpty();
        }

        @Test
        @DisplayName("R4: a string field's embedded newline, carriage return and tab are "
                + "escaped, not printed literally - unescaped, they break both /facts' table "
                + "layout and the rendering's own pasteable-into-/insert promise")
        void controlCharactersInAStringFieldAreEscaped() {
            declarePerson();
            Object ann = constructedFact("Person", Map.of("name", "\"line1\\nline2\\ttab\\rcr\""));

            List<FieldValue> fields = codec.fieldsOf(ann);

            assertThat(fields.get(0)).isEqualTo(new FieldValue("name", "\"line1\\nline2\\ttab\\rcr\""));
        }

        private Object constructedFact(String typeName, Map<String, String> assignments) {
            FactConstructionResult result = codec.constructFromAssignments(typeName, assignments);
            return ((FactConstructionResult.Constructed) result).fact();
        }
    }

    @Nested
    @DisplayName("renderAny: the D-16 rendering rule shared by /query's bound cells and "
            + "/eval's result (US-09 task T5)")
    class RenderAny {

        @Test
        @DisplayName("T5's own first failing test: a declared-type instance renders as its "
                + "full assignment-notation literal")
        void aDeclaredTypeInstanceRendersAsItsLiteral() {
            declarePerson();
            Object ann = constructedFact("Person", Map.of("name", "\"Ann\"", "age", "30"));

            assertThat(codec.renderAny(ann)).isEqualTo("Person(name=\"Ann\", age=30)");
        }

        @Test
        @DisplayName("a scalar renders through the plain value rule, not as a fact literal")
        void aScalarRendersThroughThePlainValueRule() {
            assertThat(codec.renderAny(42)).isEqualTo("42");
            assertThat(codec.renderAny("hi")).isEqualTo("\"hi\"");
        }

        @Test
        @DisplayName("null renders as the literal text 'null'")
        void nullRendersAsLiteralNull() {
            assertThat(codec.renderAny(null)).isEqualTo("null");
        }

        private Object constructedFact(String typeName, Map<String, String> assignments) {
            FactConstructionResult result = codec.constructFromAssignments(typeName, assignments);
            return ((FactConstructionResult.Constructed) result).fact();
        }
    }

    @Nested
    @DisplayName("reading a fact's fields with their declared types (US-20 task T3)")
    class FieldDetailsOf {

        @Test
        @DisplayName("T3's own first failing test: fieldDetailsOf reads name and age back, in "
                + "declaration order, each paired with its declared type")
        void readsFieldsBackWithDeclaredTypes() {
            declarePerson();
            Object ann = constructedFact("Person", Map.of("name", "\"Ann\"", "age", "30"));

            List<FieldDetail> fields = codec.fieldDetailsOf(ann);

            assertThat(fields).containsExactly(
                    new FieldDetail("name", "String", "\"Ann\""),
                    new FieldDetail("age", "int", "30"));
        }

        @Test
        @DisplayName("a fact with no matching declared type reports no fields, rather than "
                + "throwing")
        void aFactWithNoMatchingDeclaredTypeReportsNoFieldDetails() {
            Object notADeclaredType = java.util.List.of("A1", "A2");

            assertThat(codec.fieldDetailsOf(notADeclaredType)).isEmpty();
        }

        @Test
        @DisplayName("US-20 T3: a fact left behind by a declare redefinition (C-3, C-6) "
                + "reports no fields rather than throwing ClassCastException")
        void aStaleGenerationFactReportsNoFieldDetailsRatherThanThrowing() {
            declarePerson();
            Object staleAnn = constructedFact("Person", Map.of("name", "\"Ann\"", "age", "30"));

            shell.execute("""
                    declare Person
                        name  : String
                        age   : int
                        email : String
                    end
                    """);

            assertThat(codec.fieldDetailsOf(staleAnn)).isEmpty();
        }

        private Object constructedFact(String typeName, Map<String, String> assignments) {
            FactConstructionResult result = codec.constructFromAssignments(typeName, assignments);
            return ((FactConstructionResult.Constructed) result).fact();
        }
    }

    @Nested
    @DisplayName("fieldsEqual (US-17 task T2): D-14's no-op comparison")
    class FieldsEqual {

        @Test
        @DisplayName("T2's own first failing test: two separately constructed declared-type "
                + "instances with the same fields compare equal, proving the generated "
                + "class's absent equals() does not leak through")
        void twoDeclaredTypeInstancesWithTheSameFieldsCompareEqual() {
            declarePerson();
            Object first = constructedFact("Person", Map.of("name", "\"Ann\"", "age", "30"));
            Object second = constructedFact("Person", Map.of("name", "\"Ann\"", "age", "30"));

            assertThat(codec.fieldsEqual(first, second)).isTrue();
        }

        @Test
        @DisplayName("two declared-type instances differing in one field compare unequal")
        void twoDeclaredTypeInstancesDifferingInOneFieldCompareUnequal() {
            declarePerson();
            Object first = constructedFact("Person", Map.of("name", "\"Ann\"", "age", "30"));
            Object second = constructedFact("Person", Map.of("name", "\"Ann\"", "age", "31"));

            assertThat(codec.fieldsEqual(first, second)).isFalse();
        }

        @Test
        @DisplayName("two records with the same values compare equal through Object.equals, "
                + "since FactCodec has no field-by-field access to a non-declared type")
        void twoRecordsWithTheSameValuesCompareEqual() {
            declarePerson();
            FactConstructionResult first = codec.constructFromExpression(
                    "new dev.kierat.drlshell.fixtures.PersonRecord(\"Ann\", 30)");
            FactConstructionResult second = codec.constructFromExpression(
                    "new dev.kierat.drlshell.fixtures.PersonRecord(\"Ann\", 30)");

            assertThat(codec.fieldsEqual(constructed(first), constructed(second))).isTrue();
        }

        @Test
        @DisplayName("two records with different values compare unequal - the regression "
                + "that would otherwise defeat US-17's own \"update an immutable fact\" "
                + "scenario by making fieldsOf's empty list compare every record equal")
        void twoRecordsWithDifferentValuesCompareUnequal() {
            declarePerson();
            FactConstructionResult first = codec.constructFromExpression(
                    "new dev.kierat.drlshell.fixtures.PersonRecord(\"Ann\", 30)");
            FactConstructionResult second = codec.constructFromExpression(
                    "new dev.kierat.drlshell.fixtures.PersonRecord(\"Ann\", 31)");

            assertThat(codec.fieldsEqual(constructed(first), constructed(second))).isFalse();
        }

        private Object constructed(FactConstructionResult result) {
            return ((FactConstructionResult.Constructed) result).fact();
        }

        private Object constructedFact(String typeName, Map<String, String> assignments) {
            FactConstructionResult result = codec.constructFromAssignments(typeName, assignments);
            return ((FactConstructionResult.Constructed) result).fact();
        }
    }

    @Nested
    @DisplayName("leadingCallShapeEnd (US-19 task T5): the pattern/value boundary scanner")
    class LeadingCallShapeEnd {

        @Test
        @DisplayName("T5's own first failing test: finds the boundary between two adjacent "
                + "Ident(...) shapes, the story's own worked example")
        void findsTheBoundaryBetweenTwoAdjacentCallShapes() {
            String text = "Person(name == \"Ann\") Person(name = \"Ann\", age = 31)";

            int boundary = FactCodec.leadingCallShapeEnd(text);

            assertThat(text.substring(0, boundary)).isEqualTo("Person(name == \"Ann\")");
            assertThat(text.substring(boundary).strip()).isEqualTo("Person(name = \"Ann\", age = 31)");
        }

        @Test
        @DisplayName("a nested paren inside the leading call does not end it early")
        void aNestedParenDoesNotEndItEarly() {
            String text = "Order(total == (1 + 2)) Order(total = 3)";

            int boundary = FactCodec.leadingCallShapeEnd(text);

            assertThat(text.substring(0, boundary)).isEqualTo("Order(total == (1 + 2))");
        }

        @Test
        @DisplayName("a paren inside a quoted string does not end the call early")
        void aParenInsideAQuotedStringDoesNotEndItEarly() {
            String text = "Person(name == \"A(nn)\") Person(name = \"A(nn)\")";

            int boundary = FactCodec.leadingCallShapeEnd(text);

            assertThat(text.substring(0, boundary)).isEqualTo("Person(name == \"A(nn)\")");
        }

        @Test
        @DisplayName("no closing paren at all is -1, not an exception")
        void noClosingParenIsMinusOne() {
            assertThat(FactCodec.leadingCallShapeEnd("Person(name == \"Ann\"")).isEqualTo(-1);
        }

        @Test
        @DisplayName("a single call with nothing following returns the full length")
        void aSingleCallWithNothingFollowingReturnsTheFullLength() {
            String text = "Person(name == \"Ann\")";

            assertThat(FactCodec.leadingCallShapeEnd(text)).isEqualTo(text.length());
        }
    }

    @Nested
    @DisplayName("US-11b T3: firstAssignmentSegment - the constraint-slot primitive")
    class FirstAssignmentSegment {

        @Test
        @DisplayName("T3's own first failing test: a bare '=' is found, with a clean '==' correction")
        void bareEqualsIsFoundWithCorrection() {
            Optional<FactCodec.OperatorMismatch> found = FactCodec.firstAssignmentSegment("name = \"Ann\"");

            assertThat(found).isPresent();
            assertThat(found.get().segment()).isEqualTo("name = \"Ann\"");
            assertThat(found.get().corrected()).isEqualTo("name == \"Ann\"");
        }

        @Test
        @DisplayName("a genuine comparison, no bare '=' anywhere, is not found")
        void noBareEqualsIsEmpty() {
            assertThat(FactCodec.firstAssignmentSegment("age >= 18")).isEmpty();
        }

        @Test
        @DisplayName("the first offending segment wins, in declaration order")
        void firstOffendingSegmentWins() {
            Optional<FactCodec.OperatorMismatch> found =
                    FactCodec.firstAssignmentSegment("name = \"Ann\", age == 30");

            assertThat(found).isPresent();
            assertThat(found.get().segment()).isEqualTo("name = \"Ann\"");
        }

        @Test
        @DisplayName("a body with no bare '=' anywhere among several segments is not found")
        void noOffendingSegmentAmongSeveralIsEmpty() {
            assertThat(FactCodec.firstAssignmentSegment("age >= 18, name == \"Ann\"")).isEmpty();
        }
    }

    private void declarePerson() {
        shell.execute("""
                declare Person
                    name : String
                    age  : int
                end
                """);
    }
}
