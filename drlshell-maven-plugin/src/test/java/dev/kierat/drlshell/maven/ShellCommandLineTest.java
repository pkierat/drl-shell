package dev.kierat.drlshell.maven;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class ShellCommandLineTest {

    @Test
    void startsTheJarAndPassesTheClasspathAsOneArgumentJoinedByTheSeparator() {
        assertThat(ShellCommandLine.build(":", "/jdk/bin/java", "/repo/drlshell.jar", List.of("a", "b.jar"), List.of()))
                .containsExactly("/jdk/bin/java", "-jar", "/repo/drlshell.jar", "--classpath", "a:b.jar");
    }

    @Test
    void passesNoClasspathOptionWhenThereAreNoEntries() {
        assertThat(ShellCommandLine.build(":", "java", "s.jar", List.of(), List.of())).containsExactly("java", "-jar", "s.jar");
    }

    @Test
    void aPathWithASpaceStaysInsideItsOwnArgument() {
        List<String> command = ShellCommandLine.build(":", "java", "my repo/s.jar", List.of("my project/classes", "x.jar"), List.of());

        assertThat(command).containsExactly(
                "java", "-jar", "my repo/s.jar", "--classpath", "my project/classes:x.jar");
    }

    @Test
    void anEntryIsNeverSplitOrReordered() {
        assertThat(ShellCommandLine.build(":", "java", "s.jar", List.of("z", "a", "z"), List.of()).getLast()).isEqualTo("z:a:z");
    }

    @Test
    void eachLoadedFileIsItsOwnDrlArgumentInOrderAfterTheClasspath() {
        assertThat(ShellCommandLine.build(":", "java", "s.jar", List.of("a", "b.jar"), List.of("/p/two.drl", "/p/one.drl")))
                .containsExactly("java", "-jar", "s.jar", "--classpath", "a:b.jar",
                        "--drl", "/p/two.drl", "--drl", "/p/one.drl");
    }

    @Test
    void noLoadedFilesLeavesTheCommandAsItWas() {
        assertThat(ShellCommandLine.build(":", "java", "s.jar", List.of("a"), List.of()))
                .containsExactly("java", "-jar", "s.jar", "--classpath", "a");
    }

    @Test
    void loadedFilesAreStillPassedWhenThereIsNoClasspath() {
        assertThat(ShellCommandLine.build(":", "java", "s.jar", List.of(), List.of("/p/x.drl")))
                .containsExactly("java", "-jar", "s.jar", "--drl", "/p/x.drl");
    }

    @Test
    void aLoadedPathWithASpaceIsOneArgument() {
        assertThat(ShellCommandLine.build(":", "java", "s.jar", List.of(), List.of("/my rules/a b.drl")))
                .containsExactly("java", "-jar", "s.jar", "--drl", "/my rules/a b.drl");
    }

    @Test
    void onWindowsTheClasspathIsJoinedWithASemicolonSoDriveLettersSurvive() {
        assertThat(ShellCommandLine.build(";", "java", "s.jar", List.of("C:\\p\\classes", "C:\\m2\\x.jar"), List.of()))
                .containsExactly("java", "-jar", "s.jar", "--classpath", "C:\\p\\classes;C:\\m2\\x.jar");
    }
}
