package dev.kierat.drlshell;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import dev.kierat.drlshell.spi.Engine;

/**
 * {@code
 * /help} marks every command available or unavailable against the session it was addressed at,
 * from the identical {@code CommandAvailability} evaluator {@code Shell}'s own dispatch gate
 * uses - never a second, independently-maintained judgment. Driven through {@link Shell}'s
 * own test seam against a fake {@link Engine}.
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
                    + "1.1.0's own listing, plus /watch, the one deliberate exception")
                    .allSatisfy(command -> {
                        if (command.name().equals("watch")) {
                            assertThat(command.availability()).isEqualTo(Outcome.CommandAvailabilityMark.UNAVAILABLE);
                            assertThat(command.unavailableReason()).isNotNull();
                            return;
                        }
                        assertThat(command.availability()).isEqualTo(Outcome.CommandAvailabilityMark.AVAILABLE);
                        assertThat(command.unavailableReason()).isNull();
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
                        assertThat(command.unavailableReason()).contains("insert");
                    });
            assertThat(listed.commands()).filteredOn(c -> c.name().equals("help"))
                    .as("/help itself declares nothing and is always available")
                    .allSatisfy(command -> assertThat(command.availability())
                            .isEqualTo(Outcome.CommandAvailabilityMark.AVAILABLE));
            assertThat(listed.commands()).filteredOn(c -> c.name().equals("classpath"))
                    .as("classpath needs local content, which this seam's Shell still has - "
                            + "only an attached session can make this one unavailable too")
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
            assertThat(detailed.unavailableReason()).isNotNull();
        } finally {
            shell.close();
        }
    }
}
