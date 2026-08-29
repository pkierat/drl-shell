package dev.kierat.drlshell;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * T2 (US-16): {@link CommandRegistry} in isolation, with a stub {@link ShellCommand} — the
 * real one, {@code InsertCommand}, is task T7's job and does not exist yet. This is exactly
 * the shape {@code InputClassifierTest} and {@code SnippetStoreTest} already use: test the
 * component directly, not through {@link Shell}.
 */
class CommandRegistryTest {

    @Test
    @DisplayName("T2's own first failing test: a registered command is found by its name")
    void aRegisteredCommandIsFoundByName() {
        RecordingCommand insert = new RecordingCommand("insert");
        CommandRegistry registry = new CommandRegistry(List.of(insert));

        Optional<ShellCommand> found = registry.find("insert");

        assertThat(found).contains(insert);
    }

    @Test
    @DisplayName("a name with no registry entry is not found")
    void anUnregisteredNameIsNotFound() {
        CommandRegistry registry = new CommandRegistry(List.of());

        assertThat(registry.find("insert")).isEmpty();
    }

    @Test
    @DisplayName("D-8's trade-off bought back: every registered command carries a non-blank "
            + "name, syntax and help text")
    void everyRegisteredCommandHasNonBlankMetadata() {
        CommandRegistry registry = new CommandRegistry(
                List.of(new RecordingCommand("insert"), new RecordingCommand("facts")));

        assertThat(registry.all()).allSatisfy(command -> {
            assertThat(command.name()).isNotBlank();
            assertThat(command.syntax()).isNotBlank();
            assertThat(command.help()).isNotBlank();
        });
    }

    @Test
    @DisplayName("the real Shell() registry — not a stub — carries all six milestone commands, "
            + "each with non-blank metadata (milestone review F7: the test above only ever "
            + "proved this of RecordingCommand stubs)")
    void theRealShellRegistryHasAllMilestoneCommandsWithNonBlankMetadata() {
        try (Shell shell = new Shell()) {
            CommandRegistry registry = shell.commandRegistry();

            assertThat(registry.all()).extracting(ShellCommand::name)
                    .contains("insert", "facts", "fire", "query", "delete", "update");
            assertThat(registry.all()).allSatisfy(command -> {
                assertThat(command.name()).isNotBlank();
                assertThat(command.syntax()).isNotBlank();
                assertThat(command.help()).isNotBlank();
            });
        }
    }

    private record RecordingCommand(String name) implements ShellCommand {

        @Override
        public String syntax() {
            return "/" + name + " <arguments>";
        }

        @Override
        public String help() {
            return "stub command " + name;
        }

        @Override
        public Outcome execute(String arguments) {
            return new Outcome.NoOp("executed " + name + " with [" + arguments + "]");
        }
    }
}
