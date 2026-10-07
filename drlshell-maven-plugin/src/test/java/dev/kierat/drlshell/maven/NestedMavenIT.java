package dev.kierat.drlshell.maven;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The harness itself: a real Maven, the plugin as packaged, a fixture project. Every later IT of
 * this module stands on these four facts, so they are pinned before anything else is.
 */
class NestedMavenIT {

    @TempDir
    Path projectDir;

    @Test
    @DisplayName("the fixture project compiles under the nested Maven")
    void theFixtureCompiles() {
        NestedMaven.Result result = NestedMaven.fixtureIn(projectDir).run("", "compile");

        assertThat(result.exitCode()).as(result.output()).isZero();
        assertThat(result.output()).contains("BUILD SUCCESS");
    }

    @Test
    @DisplayName("the packaged goal runs and counts the runtime classpath: the output directory and slf4j-api")
    void theGoalCountsTheRuntimeClasspath() {
        NestedMaven.Result result = NestedMaven.fixtureIn(projectDir).run("", "compile", NestedMaven.RUN_GOAL);

        assertThat(result.exitCode()).as(result.output()).isZero();
        assertThat(result.output()).contains("Resolved 2 classpath entries for scope runtime");
    }

    @Test
    @DisplayName("scope=test adds the test output directory")
    void theTestScopeIsLarger() {
        NestedMaven.Result result = NestedMaven.fixtureIn(projectDir)
                .run("", "test-compile", NestedMaven.RUN_GOAL, "-Ddrlshell.scope=test");

        assertThat(result.exitCode()).as(result.output()).isZero();
        assertThat(result.output()).contains("Resolved 3 classpath entries for scope test");
    }

    @Test
    @DisplayName("an unknown scope fails the build and names it")
    void anUnknownScopeFailsAndIsNamed() {
        NestedMaven.Result result = NestedMaven.fixtureIn(projectDir)
                .run("", "compile", NestedMaven.RUN_GOAL, "-Ddrlshell.scope=bogus");

        assertThat(result.exitCode()).isNotZero();
        assertThat(result.output()).contains("bogus");
    }
}
