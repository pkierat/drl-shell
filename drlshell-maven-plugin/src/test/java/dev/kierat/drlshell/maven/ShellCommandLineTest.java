package dev.kierat.drlshell.maven;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class ShellCommandLineTest {

    @Test
    void startsTheJarAndPassesTheClasspathAsOneColonJoinedArgument() {
        assertThat(ShellCommandLine.build("/jdk/bin/java", "/repo/drlshell.jar", List.of("a", "b.jar")))
                .containsExactly("/jdk/bin/java", "-jar", "/repo/drlshell.jar", "--classpath", "a:b.jar");
    }

    @Test
    void passesNoClasspathOptionWhenThereAreNoEntries() {
        assertThat(ShellCommandLine.build("java", "s.jar", List.of())).containsExactly("java", "-jar", "s.jar");
    }

    @Test
    void aPathWithASpaceStaysInsideItsOwnArgument() {
        List<String> command = ShellCommandLine.build("java", "my repo/s.jar", List.of("my project/classes", "x.jar"));

        assertThat(command).containsExactly(
                "java", "-jar", "my repo/s.jar", "--classpath", "my project/classes:x.jar");
    }

    @Test
    void anEntryIsNeverSplitOrReordered() {
        assertThat(ShellCommandLine.build("java", "s.jar", List.of("z", "a", "z")).getLast()).isEqualTo("z:a:z");
    }
}
