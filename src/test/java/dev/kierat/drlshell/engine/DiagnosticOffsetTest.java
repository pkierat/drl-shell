package dev.kierat.drlshell.engine;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.kie.api.builder.Message;

/**
 * Pins C-4: an engine diagnostic's line number counts from the top of the generated
 * resource, so it is offset from the user's own text by however many lines the preamble
 * occupies. `DiagnosticMapper` subtracts that; this test is what stops the offset silently
 * becoming a constant.
 */
class DiagnosticOffsetTest {

    /** Line 1 of what the user typed. Nothing above it is theirs. */
    private static final String USER_TEXT = """
            rule "broken"
            when
                $p : Persn(age >= 18)
            then
            end
            """;

    private static final int USER_LINE_OF_ERROR = 3;

    @Test
    @DisplayName("the reported line is offset by exactly the preamble's line count")
    void offsetEqualsPreambleLength() {
        assertThat(reportedLineFor(preambleOf(0))).isEqualTo(USER_LINE_OF_ERROR + 1);
        assertThat(reportedLineFor(preambleOf(1))).isEqualTo(USER_LINE_OF_ERROR + 2);
        assertThat(reportedLineFor(preambleOf(4))).isEqualTo(USER_LINE_OF_ERROR + 5);
    }

    @Test
    @DisplayName("so the offset varies with the number of active imports and globals")
    void offsetIsNotAConstant() {
        int withNothing = reportedLineFor(preambleOf(0));
        int withFour = reportedLineFor(preambleOf(4));

        assertThat(withFour - withNothing)
                .as("C-4: DiagnosticMapper must subtract the preamble it actually generated, "
                        + "not a fixed number")
                .isEqualTo(4);
    }

    /** A package line plus {@code extras} further declaration lines, as PreambleBuilder emits. */
    private static String preambleOf(int extras) {
        StringBuilder preamble = new StringBuilder("package shell;\n");
        for (int i = 0; i < extras; i++) {
            preamble.append("global java.util.List sink").append(i).append(";\n");
        }
        return preamble.toString();
    }

    private static int reportedLineFor(String preamble) {
        try (SessionFixture fixture = new SessionFixture()) {
            fixture.write("broken", preamble + USER_TEXT);
            List<Message> errors = fixture.buildAll();
            assertThat(errors).as("the snippet must fail to compile").isNotEmpty();
            return errors.get(0).getLine();
        }
    }
}
