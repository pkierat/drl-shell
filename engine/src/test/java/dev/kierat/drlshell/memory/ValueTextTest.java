package dev.kierat.drlshell.memory;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * {@link ValueText}'s own scanners, split out of {@code FactCodecTest} (T-6 of the M16 plan) when
 * the class they test moved with them - both halves unchanged in what they assert.
 */
class ValueTextTest {

    @Nested
    @DisplayName("leadingCallShapeEnd: the pattern/value boundary scanner")
    class LeadingCallShapeEnd {

        @Test
        @DisplayName("finds the boundary between two adjacent "
                + "Ident(...) shapes, the story's own worked example")
        void findsTheBoundaryBetweenTwoAdjacentCallShapes() {
            String text = "Person(name == \"Ann\") Person(name = \"Ann\", age = 31)";

            int boundary = ValueText.leadingCallShapeEnd(text);

            assertThat(text.substring(0, boundary)).isEqualTo("Person(name == \"Ann\")");
            assertThat(text.substring(boundary).strip()).isEqualTo("Person(name = \"Ann\", age = 31)");
        }

        @Test
        @DisplayName("a nested paren inside the leading call does not end it early")
        void aNestedParenDoesNotEndItEarly() {
            String text = "Order(total == (1 + 2)) Order(total = 3)";

            int boundary = ValueText.leadingCallShapeEnd(text);

            assertThat(text.substring(0, boundary)).isEqualTo("Order(total == (1 + 2))");
        }

        @Test
        @DisplayName("a paren inside a quoted string does not end the call early")
        void aParenInsideAQuotedStringDoesNotEndItEarly() {
            String text = "Person(name == \"A(nn)\") Person(name = \"A(nn)\")";

            int boundary = ValueText.leadingCallShapeEnd(text);

            assertThat(text.substring(0, boundary)).isEqualTo("Person(name == \"A(nn)\")");
        }

        @Test
        @DisplayName("no closing paren at all is -1, not an exception")
        void noClosingParenIsMinusOne() {
            assertThat(ValueText.leadingCallShapeEnd("Person(name == \"Ann\"")).isEqualTo(-1);
        }

        @Test
        @DisplayName("a single call with nothing following returns the full length")
        void aSingleCallWithNothingFollowingReturnsTheFullLength() {
            String text = "Person(name == \"Ann\")";

            assertThat(ValueText.leadingCallShapeEnd(text)).isEqualTo(text.length());
        }
    }

    @Nested
    @DisplayName("firstAssignmentSegment - the constraint-slot primitive")
    class FirstAssignmentSegment {

        @Test
        @DisplayName("a bare '=' is found, with a clean '==' correction")
        void bareEqualsIsFoundWithCorrection() {
            Optional<ValueText.OperatorMismatch> found = ValueText.firstAssignmentSegment("name = \"Ann\"");

            assertThat(found).isPresent();
            assertThat(found.get().segment()).isEqualTo("name = \"Ann\"");
            assertThat(found.get().corrected()).isEqualTo("name == \"Ann\"");
        }

        @Test
        @DisplayName("a genuine comparison, no bare '=' anywhere, is not found")
        void noBareEqualsIsEmpty() {
            assertThat(ValueText.firstAssignmentSegment("age >= 18")).isEmpty();
        }

        @Test
        @DisplayName("the first offending segment wins, in declaration order")
        void firstOffendingSegmentWins() {
            Optional<ValueText.OperatorMismatch> found =
                    ValueText.firstAssignmentSegment("name = \"Ann\", age == 30");

            assertThat(found).isPresent();
            assertThat(found.get().segment()).isEqualTo("name = \"Ann\"");
        }

        @Test
        @DisplayName("a body with no bare '=' anywhere among several segments is not found")
        void noOffendingSegmentAmongSeveralIsEmpty() {
            assertThat(ValueText.firstAssignmentSegment("age >= 18, name == \"Ann\"")).isEmpty();
        }
    }
}
