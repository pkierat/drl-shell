package dev.kierat.drlshell.command;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import dev.kierat.drlshell.Shell;
import dev.kierat.drlshell.spi.Primitive;

/**
 * {@code T-1} of {@code docs/tasks/M25/completing-options.adoc}: {@link CommandOptions} extracts
 * every {@code --<name>} option from {@link ShellCommand#syntax()} - {@code d-source} - and this
 * test is {@code d-guard}: a table, one row per command, written from each command's own
 * behaviour rather than from its source, so drift between a command's options and its usage line
 * fails here by name. Mirrors {@link CommandCapabilityDeclarationsTest}'s own registry-enumerating
 * shape.
 */
class CommandOptionsTest {

    /** One row per registered command, written from what each command actually accepts. */
    private static final Map<String, Set<String>> EXPECTED = Map.ofEntries(
            Map.entry("agenda", Set.of("--wait")),
            Map.entry("!", Set.of()),
            Map.entry("classpath", Set.of("--force")),
            Map.entry("connect", Set.of("--mode", "--alias", "--connector")),
            Map.entry("delete", Set.of("--force", "--wait", "--all")),
            Map.entry("drop", Set.of("--force")),
            Map.entry("edit", Set.of()),
            Map.entry("eval", Set.of()),
            Map.entry("facts", Set.of("--wait", "--after", "--before", "--limit", "--max-facts")),
            Map.entry("fire", Set.of("--force", "--wait", "--agenda-group")),
            Map.entry("global", Set.of("--force", "--wait")),
            Map.entry("globals", Set.of("--wait")),
            Map.entry("help", Set.of()),
            Map.entry("history", Set.of("--rerun")),
            Map.entry("insert", Set.of("--force", "--wait")),
            Map.entry("list", Set.of("--all")),
            Map.entry("open", Set.of()),
            Map.entry("query", Set.of("--wrap", "--vertical")),
            Map.entry("reset", Set.of("--facts")),
            Map.entry("rules", Set.of()),
            Map.entry("save", Set.of("--force")),
            Map.entry("session", Set.of("--alias")),
            Map.entry("set", Set.of()),
            Map.entry("types", Set.of()),
            Map.entry("update", Set.of("--force", "--wait", "--all")),
            Map.entry("watch", Set.of("--wait")));

    @Test
    void everyCommandsOptionsMatchWhatItsSyntaxDeclares() {
        Shell shell = new Shell();
        try {
            for (ShellCommand command : shell.commandRegistry().all()) {
                Set<String> expected = EXPECTED.get(command.name());
                assertThat(expected)
                        .as(command.name() + " has no row in this test's own table - add one")
                        .isNotNull();
                assertThat(CommandOptions.of(command))
                        .as(command.name() + "'s extracted options versus its own syntax()")
                        .isEqualTo(expected);
            }
        } finally {
            shell.close();
        }
    }

    @Test
    void everyRowInTheTableIsARealCommand() {
        Shell shell = new Shell();
        try {
            Set<String> registered = shell.commandRegistry().all().stream()
                    .map(ShellCommand::name)
                    .collect(java.util.stream.Collectors.toSet());
            assertThat(EXPECTED.keySet()).isEqualTo(registered);
        } finally {
            shell.close();
        }
    }

    @Test
    void theAlternationInFireSyntaxIsNotConfused() {
        ShellCommand fire = fixture("/fire [--force] [--wait <duration|forever>] [n] | --agenda-group <g>");

        assertThat(CommandOptions.of(fire)).containsExactlyInAnyOrder("--force", "--wait", "--agenda-group");
    }

    @Test
    void theAlternationInQuerySyntaxIsNotConfused() {
        ShellCommand query = fixture("/query <name>(<args>) | [--wrap|--vertical] <patterns>");

        assertThat(CommandOptions.of(query)).containsExactlyInAnyOrder("--wrap", "--vertical");
    }

    @Test
    void anOptionlessCommandYieldsNothing() {
        ShellCommand types = fixture("/types");

        assertThat(CommandOptions.of(types)).isEmpty();
    }

    @Test
    void waitAfterAndBeforeRequireAwait() {
        assertThat(CommandOptions.primitiveFor("--wait")).contains(Primitive.AWAIT);
        assertThat(CommandOptions.primitiveFor("--after")).contains(Primitive.AWAIT);
        assertThat(CommandOptions.primitiveFor("--before")).contains(Primitive.AWAIT);
    }

    @Test
    void anOptionWithNoAvailabilityRequirementIsUnconstrained() {
        assertThat(CommandOptions.primitiveFor("--force")).isEmpty();
        assertThat(CommandOptions.primitiveFor("--agenda-group")).isEmpty();
    }

    private static ShellCommand fixture(String syntax) {
        return new ShellCommand() {
            @Override
            public String name() {
                return "fixture";
            }

            @Override
            public String syntax() {
                return syntax;
            }

            @Override
            public String help() {
                return "";
            }

            @Override
            public String topic() {
                return "";
            }

            @Override
            public String example() {
                return "";
            }

            @Override
            public dev.kierat.drlshell.Outcome execute(String arguments) {
                throw new UnsupportedOperationException();
            }
        };
    }
}
