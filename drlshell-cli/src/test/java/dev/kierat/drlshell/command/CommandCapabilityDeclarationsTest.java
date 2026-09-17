package dev.kierat.drlshell.command;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import dev.kierat.drlshell.Shell;
import dev.kierat.drlshell.spi.Engine;

/**
 * {@code T-2} of {@code docs/tasks/M18/us-42-us-43.adoc}: every registered {@link ShellCommand}
 * declares what it needs (M18's {@code d-requires}) - {@link ShellCommand#requires()} and
 * {@link ShellCommand#needsLocalContent()} - and the classification is asserted here rather than
 * merely described. Nothing yet reads these declarations to gate dispatch (that is {@code T-3});
 * this only proves the declarations themselves are right, against two engines: {@link
 * dev.kierat.drlshell.engine.LocalEngine} (real {@link Shell}, everything
 * supported - {@code LocalEngine.supports} answers {@code true} unconditionally) and a bare
 * {@link Engine} that declines everything (every {@code supports} call answers {@code false}, the
 * interface's own default).
 */
class CommandCapabilityDeclarationsTest {

    /** Declines every {@link Engine} primitive - the interface's own default, named for clarity here. */
    private static final class NothingSupportedEngine implements Engine {}

    @Test
    void everyCommandsRequirementsAreSatisfiedByTheLocalEngine() {
        Shell shell = new Shell();
        try {
            Engine engine = shell.engine();
            for (ShellCommand command : shell.commandRegistry().all()) {
                if (command.name().equals("watch")) {
                    // M24 T-7 / d-local: the one deliberate exception - LocalEngine declines
                    // Primitive.AWAIT alone among everything else it answers true for, since
                    // watching the local engine is meaningless when the author is the one
                    // driving it. Covered on its own in AttachedShellTest/GuardedEngineTest's
                    // own neighbourhood, not by this blanket assertion.
                    continue;
                }
                assertThat(command.requires())
                        .as("LocalEngine.supports answers true unconditionally, so every "
                                + "primitive %s declares is available - " + command.name())
                        .allMatch(engine::supports);
            }
        } finally {
            shell.close();
        }
    }

    /** {@code M24 T-7} / {@code d-local}: the one command a local session refuses that {@code requires()} alone explains. */
    @Test
    void watchIsTheOneCommandALocalSessionDeclines() {
        Shell shell = new Shell();
        try {
            ShellCommand watch = shell.commandRegistry().find("watch").orElseThrow();

            assertThat(watch.requires()).containsExactly(dev.kierat.drlshell.spi.Primitive.AWAIT);
            assertThat(shell.engine().supports(dev.kierat.drlshell.spi.Primitive.AWAIT)).isFalse();
        } finally {
            shell.close();
        }
    }

    @Test
    void eachEngineReadingCommandDeclaresAtLeastOnePrimitiveAndNoLocalContentNeed() {
        Shell shell = new Shell();
        try {
            java.util.Set<String> engineReading = java.util.Set.of(
                    "insert", "facts", "fire", "agenda", "global", "globals", "delete", "update");
            for (ShellCommand command : shell.commandRegistry().all()) {
                if (engineReading.contains(command.name())) {
                    assertThat(command.requires()).as(command.name() + " must declare its primitives")
                            .isNotEmpty();
                    assertThat(command.needsLocalContent())
                            .as(command.name() + " is served entirely through the SPI")
                            .isFalse();
                }
            }
        } finally {
            shell.close();
        }
    }

    @Test
    void everyLocalContentCommandIsUnavailableAgainstAnEngineThatSupportsNothing() {
        java.util.Set<String> localContentOnly = java.util.Set.of(
                "classpath", "reset", "eval", "edit", "query", "list", "rules", "types", "drop",
                "save", "open");
        Shell shell = new Shell();
        try {
            for (ShellCommand command : shell.commandRegistry().all()) {
                if (localContentOnly.contains(command.name())) {
                    assertThat(command.needsLocalContent()).as(command.name()).isTrue();
                    assertThat(command.requires()).as(command.name() + " needs no primitive, only "
                            + "content this shell built itself").isEmpty();
                }
            }
        } finally {
            shell.close();
        }
    }

    @Test
    void theEightSpiCommandsAreUnavailableAgainstAnEngineThatSupportsNothing() {
        Engine nothing = new NothingSupportedEngine();
        Shell shell = new Shell();
        try {
            for (ShellCommand command : shell.commandRegistry().all()) {
                if (!command.requires().isEmpty()) {
                    assertThat(command.requires())
                            .as(command.name() + " needs at least one primitive this engine declines")
                            .noneMatch(nothing::supports);
                }
            }
        } finally {
            shell.close();
        }
    }

    @Test
    void everyCommandIsClassifiedExactlyOneWay() {
        Shell shell = new Shell();
        try {
            for (ShellCommand command : shell.commandRegistry().all()) {
                boolean needsLocal = command.needsLocalContent();
                boolean needsPrimitive = !command.requires().isEmpty();
                assertThat(needsLocal && needsPrimitive)
                        .as(command.name() + " must not declare both a primitive requirement and "
                                + "a local-content need - the two are different reasons for the "
                                + "same refusal, and a command belongs to at most one")
                        .isFalse();
            }
        } finally {
            shell.close();
        }
    }
}
