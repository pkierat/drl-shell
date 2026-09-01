package dev.kierat.drlshell.command;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.Shell;

/**
 * T2 (US-16): {@link CommandRegistry} in isolation, with a stub {@link ShellCommand} - the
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
    @DisplayName("the real Shell() registry - not a stub - carries all twelve milestone "
            + "commands, each with non-blank metadata (milestone review F7: the test above "
            + "only ever proved this of RecordingCommand stubs)")
    void theRealShellRegistryHasAllMilestoneCommandsWithNonBlankMetadata() {
        try (Shell shell = new Shell()) {
            CommandRegistry registry = shell.commandRegistry();

            assertThat(registry.all()).extracting(ShellCommand::name)
                    .contains("help", "classpath", "insert", "facts", "fire", "query", "delete",
                            "update", "list", "rules", "types", "drop", "save");
            assertThat(registry.all()).allSatisfy(command -> {
                assertThat(command.name()).isNotBlank();
                assertThat(command.syntax()).isNotBlank();
                assertThat(command.help()).isNotBlank();
                assertThat(command.topic()).isNotBlank();
                assertThat(command.example()).isNotBlank();
            });
        }
    }

    @Test
    @DisplayName("T2 (US-05): registration order is preserved as iteration order, not "
            + "scrambled by the backing map")
    void registrationOrderIsPreservedAsIterationOrder() {
        CommandRegistry registry = new CommandRegistry(
                List.of(new RecordingCommand("zebra"), new RecordingCommand("apple"),
                        new RecordingCommand("mango")));

        assertThat(registry.all()).extracting(ShellCommand::name)
                .containsExactly("zebra", "apple", "mango");
    }

    @Test
    @DisplayName("T2 (US-05): suggest finds a one-edit typo, capped at three, and finds "
            + "nothing for an unrelated name")
    void suggestFindsCloseNamesOnly() {
        CommandRegistry registry = new CommandRegistry(
                List.of(new RecordingCommand("help"), new RecordingCommand("insert"),
                        new RecordingCommand("facts"), new RecordingCommand("fire"),
                        new RecordingCommand("query"), new RecordingCommand("delete"),
                        new RecordingCommand("update")));

        assertThat(registry.suggest("hlep")).containsExactly("help");
        assertThat(registry.suggest("nonsense")).isEmpty();
    }

    @Test
    @DisplayName("T2 (US-05): suggest never returns more than three names")
    void suggestIsCappedAtThree() {
        CommandRegistry registry = new CommandRegistry(
                List.of(new RecordingCommand("aaaa"), new RecordingCommand("aaab"),
                        new RecordingCommand("aaba"), new RecordingCommand("abaa"),
                        new RecordingCommand("baaa")));

        assertThat(registry.suggest("aaaa")).hasSizeLessThanOrEqualTo(3);
    }

    @Test
    @DisplayName("T2 (US-05): suggest on an empty registry returns an empty list, never throws")
    void suggestOnEmptyRegistryIsEmpty() {
        CommandRegistry registry = new CommandRegistry(List.of());

        assertThat(registry.suggest("anything")).isEmpty();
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
        public String topic() {
            return "Test";
        }

        @Override
        public String example() {
            return "/" + name + " example";
        }

        @Override
        public Outcome execute(String arguments) {
            return new Outcome.NoOp("executed " + name + " with [" + arguments + "]");
        }
    }
}
