package dev.kierat.drlshell;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import dev.kierat.drlshell.spi.Engine;

/**
 * {@code T-4} of {@code docs/tasks/M18/us-42-us-43.adoc}, {@code US-43}'s third scenario: {@code
 * /help} marks every command available or unavailable against the session it was addressed at,
 * from the identical {@code CommandAvailability} evaluator {@code Shell}'s own dispatch gate
 * uses (T-3) - never a second, independently-maintained judgment. Driven through {@link Shell}'s
 * own test seam against a fake {@link Engine}, since no real {@code Connector} exists yet
 * (T-6).
 */
class HelpAvailabilityMarkingTest {

    private static final class SupportsNothing implements Engine {}

    @Test
    void aRealLocalSessionsHelpMarksEveryCommandAvailableExceptWatch() {
        Shell shell = new Shell();
        try {
            Outcome.CommandsListed listed = (Outcome.CommandsListed) shell.execute("/help").orElseThrow();

            assertThat(listed.commands()).as("LocalEngine.supports answers true unconditionally, and every "
                    + "session has its own local content, so every command but watch is unmarked - "
                    + "1.1.0's own listing, plus M24 T-7's one deliberate exception (d-local)")
                    .allSatisfy(command -> {
                        if (command.name().equals("watch")) {
                            assertThat(command.availability()).isEqualTo(Outcome.CommandAvailabilityMark.UNAVAILABLE);
                            assertThat(command.unavailableReason()).isPresent();
                            return;
                        }
                        assertThat(command.availability()).isEqualTo(Outcome.CommandAvailabilityMark.AVAILABLE);
                        assertThat(command.unavailableReason()).isEmpty();
                    });
        } finally {
            shell.close();
        }
    }

    @Test
    void aRestrictiveEngineMarksTheDependentCommandsUnavailable() {
        Shell shell = new Shell(new SupportsNothing());
        try {
            Outcome.CommandsListed listed = (Outcome.CommandsListed) shell.execute("/help").orElseThrow();

            assertThat(listed.commands()).filteredOn(c -> c.name().equals("insert"))
                    .as("insert declares Primitive.INSERT, which this engine declines")
                    .allSatisfy(command -> {
                        assertThat(command.availability()).isEqualTo(Outcome.CommandAvailabilityMark.UNAVAILABLE);
                        assertThat(command.unavailableReason()).isPresent().get().asString().contains("insert");
                    });
            assertThat(listed.commands()).filteredOn(c -> c.name().equals("help"))
                    .as("/help itself declares nothing and is always available")
                    .allSatisfy(command -> assertThat(command.availability())
                            .isEqualTo(Outcome.CommandAvailabilityMark.AVAILABLE));
            assertThat(listed.commands()).filteredOn(c -> c.name().equals("classpath"))
                    .as("classpath needs local content, which this seam's Shell still has - "
                            + "T-7 is what can make this one unavailable too")
                    .allSatisfy(command -> assertThat(command.availability())
                            .isEqualTo(Outcome.CommandAvailabilityMark.AVAILABLE));
        } finally {
            shell.close();
        }
    }

    @Test
    void helpForOneCommandCarriesTheSameMarkingAsTheListing() {
        Shell shell = new Shell(new SupportsNothing());
        try {
            Outcome.CommandDetailed detailed = (Outcome.CommandDetailed) shell.execute("/help insert").orElseThrow();

            assertThat(detailed.availability()).isEqualTo(Outcome.CommandAvailabilityMark.UNAVAILABLE);
            assertThat(detailed.unavailableReason()).isPresent();
        } finally {
            shell.close();
        }
    }
}
