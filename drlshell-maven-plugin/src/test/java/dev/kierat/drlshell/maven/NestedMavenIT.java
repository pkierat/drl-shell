package dev.kierat.drlshell.maven;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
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

    private static final String SHELL_DROOLS = System.getProperty("shell.drools.version");

    private static final String FIRING_SCRIPT = """
            import com.acme.Order;
            rule "any order"
            when
                $o : Order()
            then
                System.out.println("RULE-FIRED-ON-ORDER");
            end
            /insert new com.acme.Order()
            /fire
            """;

    /** Adds {@code org.kie:kie-api} at {@code version} and {@code scope} to the copied fixture's pom. */
    private void dependOnKieApi(String version, String scope) throws Exception {
        Path pom = projectDir.resolve("pom.xml");
        String dependency = "<dependency><groupId>org.kie</groupId><artifactId>kie-api</artifactId><version>"
                + version + "</version><scope>" + scope + "</scope></dependency>";
        Files.writeString(pom, Files.readString(pom).replace("<dependencies>", "<dependencies>" + dependency));
    }

    private static final String DROOLS_WARNING = "[WARNING] The project depends on Drools";

    @Test
    @DisplayName("a project on a different Drools is warned once, before the shell starts, and the rule still fires")
    void aDifferentDroolsIsWarnedAboutAndStillWorks() throws Exception {
        assertThat(SHELL_DROOLS).isNotEqualTo("10.1.0");
        NestedMaven fixture = NestedMaven.fixtureIn(projectDir);
        dependOnKieApi("10.1.0", "compile");

        NestedMaven.Result result = fixture.run(FIRING_SCRIPT, "compile", NestedMaven.RUN_GOAL);

        String out = result.output();
        assertThat(result.exitCode()).as(out).isZero();
        assertThat(out.split(java.util.regex.Pattern.quote(DROOLS_WARNING), -1)).as(out).hasSize(2);
        assertThat(out).contains("10.1.0").contains(SHELL_DROOLS).contains("BUILD SUCCESS");
        int warning = out.indexOf(DROOLS_WARNING);
        assertThat(out.lines().filter(l -> l.contains(DROOLS_WARNING)).findFirst().orElseThrow())
                .contains("Drools 10.1.0").contains("Drools " + SHELL_DROOLS);
        assertThat(out.indexOf("No terminal was found")).as(out).isGreaterThan(warning);
        assertThat(out.indexOf("RULE-FIRED-ON-ORDER")).as(out).isGreaterThan(warning);
    }

    @Test
    @DisplayName("a project on the shell's own Drools is not warned")
    void theSameDroolsIsNotWarnedAbout() throws Exception {
        NestedMaven fixture = NestedMaven.fixtureIn(projectDir);
        dependOnKieApi(SHELL_DROOLS, "compile");

        NestedMaven.Result result = fixture.run(FIRING_SCRIPT, "compile", NestedMaven.RUN_GOAL);

        assertThat(result.exitCode()).as(result.output()).isZero();
        assertThat(result.output()).doesNotContain(DROOLS_WARNING).contains("RULE-FIRED-ON-ORDER")
                .contains("BUILD SUCCESS");
    }

    @Test
    @DisplayName("a project with no Drools is not warned")
    void noDroolsIsNotWarnedAbout() {
        NestedMaven.Result result = NestedMaven.fixtureIn(projectDir).run("/classpath\n", "compile", NestedMaven.RUN_GOAL);

        assertThat(result.exitCode()).as(result.output()).isZero();
        assertThat(result.output()).doesNotContain(DROOLS_WARNING).contains("BUILD SUCCESS");
    }

    @Test
    @DisplayName("a different Drools present only in test scope is not warned about under the runtime scope")
    void aTestOnlyDroolsIsNotWarnedAboutAtRuntimeScope() throws Exception {
        NestedMaven fixture = NestedMaven.fixtureIn(projectDir);
        dependOnKieApi("10.1.0", "test");

        NestedMaven.Result result = fixture.run("/classpath\n", "compile", NestedMaven.RUN_GOAL);

        assertThat(result.exitCode()).as(result.output()).isZero();
        assertThat(result.output()).doesNotContain(DROOLS_WARNING).contains("BUILD SUCCESS");
    }

    @Test
    @DisplayName("the fixture project compiles under the nested Maven")
    void theFixtureCompiles() {
        NestedMaven.Result result = NestedMaven.fixtureIn(projectDir).run("", "compile");

        assertThat(result.exitCode()).as(result.output()).isZero();
        assertThat(result.output()).contains("BUILD SUCCESS");
    }

    @Test
    @DisplayName("a piped script runs in the shell against the project's own types and dependencies")
    void aPipedScriptRunsAgainstTheProject() {
        String script = """
                import com.acme.Order;
                rule "any order"
                when
                    $o : Order()
                then
                    System.out.println("RULE-FIRED-ON-ORDER");
                end
                /insert new com.acme.Order()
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
    @DisplayName("the test scope sees the test sources once they are compiled")
    void theTestScopeSeesTestSources() {
        String script = """
                import com.acme.OrderFixtures;
                /classpath
                """;

        NestedMaven.Result result = NestedMaven.fixtureIn(projectDir)
                .run(script, "test-compile", NestedMaven.RUN_GOAL, "-Ddrlshell.scope=test");

        assertThat(result.exitCode()).as(result.output()).isZero();
        assertThat(result.output()).contains(projectDir.resolve("target/test-classes").toString())
                .contains("BUILD SUCCESS");
    }

    @Test
    @DisplayName("an uncompiled project is refused before any shell starts, naming the directory and the command")
    void anUncompiledProjectIsRefusedBeforeTheShellStarts() {
        NestedMaven.Result result = NestedMaven.fixtureIn(projectDir).run("/classpath\n", NestedMaven.RUN_GOAL);

        assertThat(result.exitCode()).as(result.output()).isNotZero();
        assertThat(result.output()).contains("BUILD FAILURE")
                .contains(projectDir.resolve("target/classes").toString())
                .contains("mvn compile drlshell:run");
        // The notice is printed by the goal immediately before it starts the shell; the shell's own
        // refusal of a missing path would be a second sign. Neither may appear.
        assertThat(result.output()).doesNotContain("No terminal was found").doesNotContain("no such path");
    }

    @Test
    @DisplayName("the test scope with uncompiled tests is refused, naming the directory and the command")
    void uncompiledTestsAreRefusedInTheTestScope() {
        NestedMaven.Result result = NestedMaven.fixtureIn(projectDir)
                .run("/classpath\n", "compile", NestedMaven.RUN_GOAL, "-Ddrlshell.scope=test");

        assertThat(result.exitCode()).as(result.output()).isNotZero();
        assertThat(result.output()).contains("BUILD FAILURE")
                .contains(projectDir.resolve("target/test-classes").toString())
                .contains("mvn test-compile drlshell:run -Ddrlshell.scope=test");
        assertThat(result.output()).doesNotContain("No terminal was found").doesNotContain("no such path");
    }

    @Test
    @DisplayName("a test directory the project never produces is left out, and said to be")
    void aDirectoryTheProjectNeverProducesIsLeftOut() throws Exception {
        NestedMaven fixture = NestedMaven.fixtureIn(projectDir);
        try (Stream<Path> files = Files.walk(projectDir.resolve("src/test"))) {
            files.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
        }

        NestedMaven.Result result = fixture
                .run("/classpath\n", "compile", NestedMaven.RUN_GOAL, "-Ddrlshell.scope=test");

        String missing = projectDir.resolve("target/test-classes").toString();
        assertThat(result.exitCode()).as(result.output()).isZero();
        assertThat(result.output()).contains("BUILD SUCCESS").containsPattern("(?m)INFO.*" + Pattern.quote(missing)
                + ".*does not exist.*left out");
        // Named exactly once: in the log line, and not in the shell's own /classpath listing.
        assertThat(result.output().split(Pattern.quote(missing), -1)).hasSize(2);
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
    @DisplayName("a file named by drlshell.load is loaded after the classpath and its rule is registered")
    void aLoadedFileIsLoadedAfterTheClasspath() {
        // The shell's /insert cannot set a field of a classpath class, so the file's effect is seen in
        // what the shell registered from it rather than in a firing.
        String script = "/rules\n";
        NestedMaven.Result result = NestedMaven.fixtureIn(projectDir).run(script, "compile", NestedMaven.RUN_GOAL,
                "-Ddrlshell.load=src/main/resources/rules/pricing.drl");

        assertThat(result.exitCode()).as(result.output()).isZero();
        assertThat(result.output()).contains("BUILD SUCCESS").containsPattern("Loaded [0-9]+ definition\\(s\\) from .*pricing\\.drl")
                .contains("large order");
        // Three: the file's "package rules;" line is installed as "import rules.*" (US-30).
        assertThat(result.output().indexOf("Loaded 3 definition"))
                .isGreaterThan(result.output().indexOf("Added 2 classpath entries"));
    }

    @Test
    @DisplayName("several files are loaded in the order given, the second depending on the first")
    void severalFilesLoadInOrder() throws Exception {
        Path rules = Files.createDirectories(projectDir.resolve("src/main/resources/more"));
        Files.writeString(rules.resolve("first.drl"), "declare Ticket\n    id : int\nend\n");
        Files.writeString(rules.resolve("second.drl"), """
                rule "any ticket"
                when
                    Ticket()
                then
                end
                """);
        String script = """
                /insert new Ticket()
                /fire
                """;

        NestedMaven.Result result = NestedMaven.fixtureIn(projectDir).run(script, "compile", NestedMaven.RUN_GOAL,
                "-Ddrlshell.load=src/main/resources/more/first.drl, src/main/resources/more/second.drl,,");

        assertThat(result.exitCode()).as(result.output()).isZero();
        assertThat(result.output()).contains("BUILD SUCCESS").contains("any ticket");
        assertThat(result.output().indexOf("first.drl")).isLessThan(result.output().indexOf("second.drl"));
    }

    @Test
    @DisplayName("a file that does not compile stops the start with the shell's own diagnostics")
    void aBrokenFileStopsTheStart() throws Exception {
        Files.writeString(projectDir.resolve("broken.drl"), "rule \"oops\"\nwhen\n    NoSuchType()\nthen\nend\n");

        NestedMaven.Result result = NestedMaven.fixtureIn(projectDir).run("/insert new com.acme.Order()\n", "compile",
                NestedMaven.RUN_GOAL, "-Ddrlshell.load=broken.drl");

        assertThat(result.exitCode()).as(result.output()).isNotZero();
        assertThat(result.output()).contains("NoSuchType").contains("BUILD FAILURE")
                .contains("The shell exited with status 1").doesNotContain("Inserted");
    }

    @Test
    @DisplayName("load configured in the project's pom behaves as the property does")
    void loadConfiguredInThePom() throws Exception {
        NestedMaven fixture = NestedMaven.fixtureIn(projectDir);
        Path pom = projectDir.resolve("pom.xml");
        Files.writeString(pom, Files.readString(pom).replace("<build>", """
                <build>
                  <plugins>
                    <plugin>
                      <groupId>dev.kierat</groupId>
                      <artifactId>drlshell-maven-plugin</artifactId>
                      <version>%s</version>
                      <configuration>
                        <load>
                          <param>src/main/resources/rules/pricing.drl</param>
                        </load>
                      </configuration>
                    </plugin>
                  </plugins>
                """.formatted(NestedMaven.RUN_GOAL.split(":")[2])));

        NestedMaven.Result result = fixture.run("/rules\n", "compile", NestedMaven.RUN_GOAL);

        assertThat(result.exitCode()).as(result.output()).isZero();
        assertThat(result.output()).contains("BUILD SUCCESS").containsPattern("Loaded [0-9]+ definition\\(s\\) from .*pricing\\.drl");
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
