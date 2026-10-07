package dev.kierat.drlshell.maven;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A real Maven, the plugin as packaged, a fixture project: the harness's own facts, then the goal
 * starting the shell. A script on standard input is how every test here drives the shell, since
 * the nested Maven never has a terminal.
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

    // The rule that seeds the Order is deliberate: /insert's own expression cannot name a class
    // that is only on the session classpath (measured, and outside this goal's scope), whereas a
    // rule consequence can - which is what a rule over the project's own types needs.
    @Test
    @DisplayName("a piped script runs in the shell against the project's own types and dependencies")
    void aPipedScriptRunsAgainstTheProject() {
        String script = """
                import com.acme.Order;
                rule "seed"
                when
                then
                    insert(new Order());
                end
                rule "any order"
                when
                    $o : Order()
                then
                    System.out.println("RULE-FIRED-ON-ORDER");
                end
                /fire
                /classpath
                """;

        NestedMaven.Result result = NestedMaven.fixtureIn(projectDir).run(script, "compile", NestedMaven.RUN_GOAL);

        assertThat(result.exitCode()).as(result.output()).isZero();
        assertThat(result.output()).contains("RULE-FIRED-ON-ORDER")
                .contains(projectDir.resolve("target/classes").toString())
                .containsPattern("slf4j-api-2\\.0\\.17\\.jar")
                .contains("BUILD SUCCESS");
    }

    @Test
    @DisplayName("the default scope does not see test sources, and the shell's failure is the build's")
    void testSourcesAreUnknownByDefaultAndTheStatusFailsTheBuild() {
        String script = """
                import com.acme.OrderFixtures;
                """;

        NestedMaven.Result result =
                NestedMaven.fixtureIn(projectDir).run(script, "test-compile", NestedMaven.RUN_GOAL);

        assertThat(result.exitCode()).as(result.output()).isNotZero();
        assertThat(result.output()).contains("OrderFixtures").contains("BUILD FAILURE")
                .containsPattern("shell exited with status [1-9]");
    }

    @Test
    @DisplayName("a script that ends cleanly leaves the build successful")
    void aCleanScriptLeavesTheBuildSuccessful() {
        NestedMaven.Result result =
                NestedMaven.fixtureIn(projectDir).run("/classpath\n", "compile", NestedMaven.RUN_GOAL);

        assertThat(result.exitCode()).as(result.output()).isZero();
        assertThat(result.output()).contains("BUILD SUCCESS").doesNotContain("shell exited with status");
    }

    @Test
    @DisplayName("a failing script names the status")
    void aFailingScriptNamesTheStatus() {
        NestedMaven.Result result =
                NestedMaven.fixtureIn(projectDir).run("/insert new NoSuchType()\n", "compile", NestedMaven.RUN_GOAL);

        assertThat(result.exitCode()).as(result.output()).isNotZero();
        assertThat(result.output()).contains("BUILD FAILURE").containsPattern("shell exited with status [1-9]");
    }

    @Test
    @DisplayName("with no terminal, the goal says so once, before the shell prints anything")
    void noTerminalIsSaidBeforeTheShellStarts() {
        NestedMaven.Result result =
                NestedMaven.fixtureIn(projectDir).run("/classpath\n", "compile", NestedMaven.RUN_GOAL);

        String notice = "No terminal was found";
        assertThat(result.output()).containsOnlyOnce(notice);
        assertThat(result.output().indexOf(notice)).isLessThan(result.output().indexOf("Added 2 classpath entries"));
        assertThat(result.output()).contains("script");
    }

    @Test
    @DisplayName("an unknown scope fails the build and names it")
    void anUnknownScopeFailsAndIsNamed() {
        NestedMaven.Result result = NestedMaven.fixtureIn(projectDir)
                .run("", "compile", NestedMaven.RUN_GOAL, "-Ddrlshell.scope=bogus");

        assertThat(result.exitCode()).isNotZero();
        assertThat(result.output()).contains("bogus");
    }

    @Test
    @DisplayName("a Maven that is terminated takes the shell it started with it")
    void terminatingMavenEndsTheShell() throws Exception {
        NestedMaven fixture = NestedMaven.fixtureIn(projectDir);
        Process launcher = fixture.startWithOpenStandardInput("compile", NestedMaven.RUN_GOAL);
        ProcessHandle shell = null;
        try {
            shell = awaitShell(launcher);
            ProcessHandle maven = javaOf(launcher);

            maven.destroy(); // SIGTERM: the way a killed build is stopped

            boolean gone = awaitExit(shell, 10_000);
            assertThat(gone).as("the shell must not outlive the Maven that started it").isTrue();
        } finally {
            // Whatever happened above, nothing may be left running - including a shell that has been
            // orphaned and so is no longer among the launcher's descendants.
            if (shell != null) {
                shell.destroyForcibly();
            }
            launcher.descendants().forEach(ProcessHandle::destroyForcibly);
            launcher.destroyForcibly();
            launcher.waitFor();
            fixture.releaseStandardInput();
        }
    }

    /** The shell child: a descendant started as {@code java -jar .../drlshell-dist-*.jar}. */
    private static ProcessHandle awaitShell(Process launcher) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 60_000;
        while (System.currentTimeMillis() < deadline) {
            Optional<ProcessHandle> shell = launcher.descendants()
                    .filter(h -> h.info().commandLine().map(c -> c.contains("-jar") && c.contains("drlshell-dist"))
                            .orElse(false))
                    .findFirst();
            if (shell.isPresent()) {
                return shell.get();
            }
            Thread.sleep(100);
        }
        throw new AssertionError("no shell process appeared under the nested Maven");
    }

    /** {@code bin/mvn} is a script; the Maven JVM is whichever of it and its descendants runs classworlds. */
    private static ProcessHandle javaOf(Process launcher) {
        return Stream.concat(Stream.of(launcher.toHandle()), launcher.descendants())
                .filter(h -> h.info().commandLine().map(c -> c.contains("plexus-classworlds")).orElse(false))
                .findFirst()
                .orElseThrow(() -> new AssertionError("the Maven JVM was not found"));
    }

    private static boolean awaitExit(ProcessHandle handle, long millis) throws InterruptedException {
        long deadline = System.currentTimeMillis() + millis;
        while (handle.isAlive() && System.currentTimeMillis() < deadline) {
            Thread.sleep(100);
        }
        return !handle.isAlive();
    }
}
