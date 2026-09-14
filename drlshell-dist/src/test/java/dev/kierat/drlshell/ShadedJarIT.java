package dev.kierat.drlshell;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.kierat.drlshell.fixtures.CompiledClasses;

/**
 * Guards the distributable artifact.
 *
 * <p>Unit tests run against the plain Maven classpath and so cannot see shading mistakes.
 * Two such mistakes are easy to make and silent: losing the merge of
 * {@code META-INF/services/org.drools.wiring.api.ComponentsSupplier}, which breaks the
 * engine's component wiring at runtime, and reading the engine version from a package
 * manifest, which in a shaded jar reports the shell's own version instead.
 */
class ShadedJarIT {

    private static final Path JAR = Path.of("target", "drlshell.jar");
    private static final String JAVA = Path.of(System.getProperty("java.home"), "bin", "java").toString();

    /** One THIRD-PARTY.txt line: {@code (licence) [(licence) ...] Name (groupId:artifactId:version - url)}. */
    private static final Pattern THIRD_PARTY_LINE = Pattern.compile("^\\s+(\\(.*?\\)) .* \\(([^:() ]+):[^:() ]+:[^ ]+ - .*\\)$");

    /** The startup-composition fixture - a class the shaded jar's own classpath cannot see. */
    private static final String ORDER_SOURCE = """
            package com.acme.pricing;

            public class Order {
                private int total;
                public int getTotal() { return total; }
                public void setTotal(int total) { this.total = total; }
            }
            """;

    @TempDir
    Path tempDir;

    @BeforeAll
    static void jarWasBuilt() {
        assertThat(JAR).as("run `mvn package` before the integration tests").isRegularFile();
    }

    @Test
    @DisplayName("--version reports the engine version, not the shell's own")
    void versionReportsTheEngineVersion() throws Exception {
        Result result = launch("", "--version");

        assertThat(result.exitCode()).isZero();
        assertThat(result.output())
                .contains("drlshell")
                .containsPattern("drools 10\\.\\d+\\.\\d+");
    }

    @Test
    @DisplayName("an unknown option is rejected with usage text, before any Shell is "
            + "even constructed - picocli's own contract for mixinStandardHelpOptions, pinned "
            + "here rather than left an untested assumption")
    void anUnknownOptionIsRejectedWithUsageText() throws Exception {
        Result result = launch("", "--bogus-option");

        assertThat(result.exitCode()).isEqualTo(2);
        assertThat(result.output()).contains("Unknown option").contains("Usage: drlshell");
    }

    @Test
    @DisplayName("empty piped input exits cleanly, 0, with nothing to run - a subprocess's stdin is always a pipe, never a "
            + "real tty, so every launch in this class runs non-interactively. Testing the banner and prompt that only "
            + "a genuine interactive terminal prints is therefore out of this class's reach - a test must not depend on "
            + "a real TTY - and DrlShellTest.bannerNamesShellEngineAndJava() pins the banner's own text instead")
    void emptyPipedInputExitsCleanly() throws Exception {
        Result result = launch("");

        assertThat(result.exitCode()).isZero();
        assertThat(result.output()).doesNotContain("DRLShell").doesNotContain(DrlShell.PROMPT.strip());
    }

    @Test
    @DisplayName("nothing precedes the shell's own output on "
            + "any start, including the engine's own 'WARN KieProject - No files found for "
            + "KieBase defaultKieBase' line - asserted on the whole captured stream, not by "
            + "searching it for an expected string, since a search would miss the line landing "
            + "anywhere else in the output")
    void nothingPrecedesTheShellsOwnOutput() throws Exception {
        Result result = launch("");

        assertThat(result.output()).isEmpty();
    }

    @Test
    @DisplayName("declaring a type through the packaged jar prints the confirmation and exits 0 - no prompt, since piped "
            + "input never reaches InteractiveDriver anymore")
    void declaringATypePrintsTheUs07ConfirmationThroughTheJar() throws Exception {
        Result result = launch("declare Person\n    name : String\n    age  : int\nend\n");

        assertThat(result.exitCode()).isZero();
        assertThat(result.output())
                .doesNotContain(DrlShell.CONTINUATION_PROMPT.strip())
                .contains("Declared type Person(name: String, age: int)");
    }

    @Test
    @DisplayName("a rejected snippet reports the error and the session is still usable afterward, exercised against the "
            + "jar, not only the classpath. --keep-going, since a script now stops at the first failure by default and "
            + "this test's point is what happens on the far side of one, not whether it stops")
    void aRejectedSnippetReportsTheErrorAndTheJarKeepsRunning() throws Exception {
        Result result = launch("""
                declare Dog extends Mammal
                    breed : String
                end
                declare Person
                    name : String
                end
                """, "--keep-going");

        assertThat(result.exitCode()).isNotZero();
        assertThat(result.output())
                .contains("Error:")
                .contains("Declared type Person(name: String)");
    }

    @Test
    @DisplayName("--drl loads every definition in the file before the piped scenario "
            + "runs, and reports how many were loaded")
    void drlLoadsDefinitionsBeforeTheScriptRuns() throws Exception {
        Path drl = tempDir.resolve("rules.drl");
        Files.writeString(drl, """
                declare Person
                    name : String
                    age : int
                end
                rule "adult"
                when
                    $p : Person(age >= 18)
                then
                    System.out.println($p.getName());
                end
                """);

        SplitResult result = launchSplit("""
                /insert Person(name = "Ann", age = 30)
                /fire
                """, "--drl", drl.toString());

        assertThat(result.exitCode()).isZero();
        assertThat(result.stdout())
                .contains("Loaded 2 definition(s) from " + drl + ".")
                .contains("Ann");
    }

    @Test
    @DisplayName("a --drl file with a broken definition is reported, the process exits "
            + "non-zero, and the piped scenario after it never runs - no prompt over a "
            + "half-loaded session")
    void aBrokenDrlFileFailsAndNothingAfterItRuns() throws Exception {
        Path drl = tempDir.resolve("broken.drl");
        Files.writeString(drl, "declare Broken age : notAType; end\n");

        SplitResult result = launchSplit("/insert Broken(age = 1)\n", "--drl", drl.toString());

        assertThat(result.exitCode()).isNotZero();
        assertThat(result.stderr()).contains("Loaded 0 definition(s) from " + drl);
        assertThat(result.stdout())
                .as("the piped /insert must never run once startup composition failed")
                .doesNotContain("$1");
    }

    @Test
    @DisplayName("a repeated --drl loads each file in the order given - the second names "
            + "a type the first declares")
    void repeatedDrlLoadsEveryFileInOrder() throws Exception {
        Path first = tempDir.resolve("a-types.drl");
        Files.writeString(first, """
                declare Person
                    name : String
                    age : int
                end
                """);
        Path second = tempDir.resolve("b-rules.drl");
        Files.writeString(second, """
                rule "adult"
                when
                    $p : Person(age >= 18)
                then
                    System.out.println($p.getName());
                end
                """);

        SplitResult result = launchSplit("""
                /insert Person(name = "Ann", age = 30)
                /fire
                """, "--drl", first.toString(), "--drl", second.toString());

        assertThat(result.exitCode()).isZero();
        assertThat(result.stdout())
                .contains("Loaded 1 definition(s) from " + first + ".")
                .contains("Loaded 1 definition(s) from " + second + ".")
                .contains("Ann");
        assertThat(result.stdout().indexOf(first.toString()))
                .isLessThan(result.stdout().indexOf(second.toString()));
    }

    @Test
    @DisplayName("when the first of several --drl files fails, startup stops there: exit 1 "
            + "and the second file is never opened")
    void aFailingFirstDrlFileStopsTheRest() throws Exception {
        Path broken = tempDir.resolve("broken-first.drl");
        Files.writeString(broken, "declare Broken age : notAType; end\n");
        Path later = tempDir.resolve("never-opened.drl");
        Files.writeString(later, "declare Later\n    name : String\nend\n");

        SplitResult result = launchSplit("/types\n", "--drl", broken.toString(), "--drl", later.toString());

        assertThat(result.exitCode()).isEqualTo(1);
        assertThat(result.stderr()).contains("Loaded 0 definition(s) from " + broken);
        assertThat(result.stdout() + result.stderr())
                .as("the second file must never be opened, so its path is never mentioned")
                .doesNotContain(later.toString())
                .doesNotContain("Later");
    }

    @Test
    @DisplayName("a missing --drl file fails cleanly, naming the path, with no hang")
    void aMissingDrlFileFailsCleanly() throws Exception {
        SplitResult result = launchSplit("", "--drl", tempDir.resolve("no-such.drl").toString());

        assertThat(result.exitCode()).isNotZero();
        assertThat(result.stderr()).contains("no-such.drl");
    }

    @Test
    @DisplayName("--classpath adds an entry before the prompt or script, reported the "
            + "same way /classpath add reports it interactively")
    void classpathEntryIsAddedBeforeTheScriptRuns() throws Exception {
        Path entry = CompiledClasses.intoDirectory(tempDir, "com.acme.pricing.Order", ORDER_SOURCE);

        SplitResult result = launchSplit("", "--classpath", entry.toString());

        assertThat(result.exitCode()).isZero();
        assertThat(result.stdout()).contains("Added: " + entry);
    }

    @Test
    @DisplayName("a --classpath class is constructed by a fully qualified /insert expression "
            + "in a session that has declared no type")
    void aClasspathClassIsInsertableWithNothingDeclared() throws Exception {
        Path entry = CompiledClasses.intoDirectory(tempDir, "com.acme.pricing.Order", ORDER_SOURCE);

        SplitResult result = launchSplit("/insert new com.acme.pricing.Order()\n/facts\n",
                "--classpath", entry.toString());

        assertThat(result.exitCode()).isZero();
        assertThat(result.stdout()).contains("$1  Order(").contains("1 fact(s)");
        assertThat(result.stderr()).doesNotContain("could not resolve");
    }

    @Test
    @DisplayName("several --classpath entries are added as one batch and reported once, not "
            + "once per entry")
    void severalClasspathEntriesAreReportedOnce() throws Exception {
        Path first = CompiledClasses.intoDirectory(tempDir, "com.acme.pricing.Order", ORDER_SOURCE);
        Path second = Files.createDirectory(tempDir.resolve("second"));

        SplitResult result = launchSplit("", "--classpath", first + ":" + second);

        assertThat(result.exitCode()).isZero();
        assertThat(result.stdout().lines().toList()).containsExactly(
                "Added 2 classpath entries.",
                "Rebuilt rule base: 0 rule(s), 0 query(-ies). 0 fact(s) preserved.");
    }

    @Test
    @DisplayName("a batch with one missing entry appends nothing - the valid entry beside it "
            + "is neither added nor reported as added")
    void aBatchWithAMissingEntryAppendsNothing() throws Exception {
        Path valid = CompiledClasses.intoDirectory(tempDir, "com.acme.pricing.Order", ORDER_SOURCE);
        Path missing = tempDir.resolve("no-such-dir");

        SplitResult result = launchSplit("", "--classpath", valid + ":" + missing);

        assertThat(result.exitCode()).isEqualTo(1);
        assertThat(result.stdout()).as("nothing was added").doesNotContain("Added");
        assertThat(result.stderr()).contains(missing + ": no such path").doesNotContain(valid.toString());
    }

    @Test
    @DisplayName("a single --classpath entry prints exactly what it always has")
    void aSingleClasspathEntryIsUnchanged() throws Exception {
        Path entry = CompiledClasses.intoDirectory(tempDir, "com.acme.pricing.Order", ORDER_SOURCE);

        SplitResult result = launchSplit("", "--classpath", entry.toString());

        assertThat(result.stdout().lines().toList()).containsExactly(
                "Added: " + entry,
                "Rebuilt rule base: 0 rule(s), 0 query(-ies). 0 fact(s) preserved.");
    }

    @Test
    @DisplayName("a --classpath entry that does not exist fails cleanly, before any "
            + "driver runs")
    void aBadClasspathEntryFailsCleanly() throws Exception {
        SplitResult result = launchSplit("", "--classpath", tempDir.resolve("no-such-dir").toString());

        assertThat(result.exitCode()).isNotZero();
        assertThat(result.stderr()).contains("no such path");
    }

    @Test
    @DisplayName("--classpath and --drl compose in the required order - a --drl file "
            + "naming a type from a --classpath entry compiles only because the entry was "
            + "added first")
    void classpathAndDrlComposeInTheRequiredOrder() throws Exception {
        Path entry = CompiledClasses.intoDirectory(tempDir, "com.acme.pricing.Order", ORDER_SOURCE);
        Path drl = tempDir.resolve("uses-order.drl");
        Files.writeString(drl, """
                import com.acme.pricing.Order;

                rule "big order"
                when
                    $o : Order(total > 100)
                then
                    System.out.println("big order");
                end
                """);

        SplitResult composed = launchSplit("", "--classpath", entry.toString(), "--drl", drl.toString());
        assertThat(composed.exitCode()).isZero();
        assertThat(composed.stdout()).contains("Loaded 2 definition(s) from " + drl + ".");

        SplitResult reversed = launchSplit("", "--drl", drl.toString());
        assertThat(reversed.exitCode())
                .as("Order is unresolvable without the --classpath entry applied first")
                .isNotZero();
    }

    @Test
    @DisplayName("-f runs a script file to completion, no hang, exit 0 - the "
            + "milestone plan's own reproduced defect, run with a real timeout so a "
            + "regression cannot pass by hanging silently")
    void scriptFileRunsToCompletionWithoutHanging() throws Exception {
        Path script = tempDir.resolve("scenario.dsh");
        Files.writeString(script, """
                declare Person name : String; age : int; end
                rule "adult" when $p : Person(age >= 18) then System.out.println($p.getName()); end
                /insert Person(name = "Ann", age = 30)
                /fire
                /query Person($n : name)
                """);

        SplitResult result = launchSplit("", "-f", script.toString());

        assertThat(result.exitCode()).isZero();
        assertThat(result.stdout()).contains("Ann").contains("1 row(s)");
        assertThat(result.stdout()).doesNotContain(DrlShell.PROMPT.strip());
        assertThat(result.stdout()).doesNotContain("DRLShell");
    }

    @Test
    @DisplayName("a piped stdin with no -f runs in the same non-interactive mode - "
            + "no banner, no prompt")
    void pipedStdinRunsNonInteractively() throws Exception {
        SplitResult result = launchSplit("""
                declare Person name : String; age : int; end
                /insert Person(name = "Ann", age = 30)
                """);

        assertThat(result.exitCode()).isZero();
        assertThat(result.stdout()).contains("$1  Person(name=\"Ann\", age=30)");
        assertThat(result.stdout()).doesNotContain(DrlShell.PROMPT.strip());
        assertThat(result.stdout()).doesNotContain("DRLShell");
    }

    @Test
    @DisplayName("a failing line's error reaches standard error, naming the file and "
            + "line, execution stops at the first failure, and the process exits non-zero")
    void failureIsSignalledOnStderrAndStopsExecution() throws Exception {
        Path script = tempDir.resolve("fail.dsh");
        Files.writeString(script, """
                declare Person age : int; end
                declare Broken age : notAType; end
                /insert Person(age = 30)
                """);

        SplitResult result = launchSplit("", "-f", script.toString());

        assertThat(result.exitCode()).isNotZero();
        assertThat(result.stderr()).contains("fail.dsh:2:");
        assertThat(result.stdout())
                .as("execution must stop at the first failure - the /insert on line 3 never runs")
                .doesNotContain("$1");
        assertThat(result.stdout()).doesNotContain("Error:");
        assertThat(result.stderr()).doesNotContain("$1");
    }

    @Test
    @DisplayName("--keep-going continues past a failure; the process still exits "
            + "non-zero")
    void keepGoingContinuesPastAFailure() throws Exception {
        Path script = tempDir.resolve("fail.dsh");
        Files.writeString(script, """
                declare Person age : int; end
                declare Broken age : notAType; end
                /insert Person(age = 30)
                """);

        SplitResult result = launchSplit("", "-f", script.toString(), "--keep-going");

        assertThat(result.exitCode()).isNotZero();
        assertThat(result.stderr()).contains("fail.dsh:2:");
        assertThat(result.stdout()).contains("$1");
    }

    @Test
    @DisplayName("comments and blank lines are ignored in a script")
    void commentsAndBlankLinesAreIgnored() throws Exception {
        Path script = tempDir.resolve("comments.dsh");
        Files.writeString(script, """
                // a leading comment
                # a hash comment

                declare Person
                    // a field-block comment
                    age : int
                end
                """);

        SplitResult result = launchSplit("", "-f", script.toString());

        assertThat(result.exitCode()).isZero();
        assertThat(result.stdout()).contains("Declared type Person(age: int)");
    }

    @Test
    @DisplayName("a missing -f file fails cleanly with no hang, before any Shell "
            + "is even constructed")
    void aMissingScriptFileFailsCleanly() throws Exception {
        SplitResult result = launchSplit("", "-f", tempDir.resolve("no-such.dsh").toString());

        assertThat(result.exitCode()).isNotZero();
        assertThat(result.stderr()).contains("no-such.dsh");
    }

    @Test
    @DisplayName("the ComponentsSupplier service files of every wiring module are merged")
    void componentsSupplierServicesAreMerged() throws Exception {
        List<String> providers = readEntry("META-INF/services/org.drools.wiring.api.ComponentsSupplier")
                .lines()
                .map(String::strip)
                .filter(line -> !line.isEmpty() && !line.startsWith("#"))
                .toList();

        assertThat(providers)
                .as("a lost merge here leaves the engine unable to wire itself up")
                .hasSizeGreaterThan(1)
                .allSatisfy(provider -> assertThat(provider).startsWith("org.drools.wiring."));
    }

    @Test
    @DisplayName("--format json emits one JSON object per line on stdout, never the "
            + "colored/table text a text-format run would")
    void formatJsonEmitsOneObjectPerLine() throws Exception {
        Path script = tempDir.resolve("scenario.dsh");
        Files.writeString(script, """
                declare Person name : String; age : int; end
                /insert Person(name = "Ann", age = 30)
                """);

        SplitResult result = launchSplit("", "-f", script.toString(), "--format", "json");

        assertThat(result.exitCode()).isZero();
        assertThat(result.stdout())
                .as("one compact JSON object per line, not the colored/table text a text-format run would print")
                .contains("\"kind\":\"Defined\"").contains("\"kind\":\"Inserted\"")
                .doesNotContain(DrlShell.PROMPT.strip());
    }

    @Test
    @DisplayName("a failing line's JSON reaches stderr with source/line as structured "
            + "fields, ok:false - never a text-style \"file:line:\" prefix, which would not be "
            + "valid JSON")
    void formatJsonFailureReachesStderrWithStructuredLocation() throws Exception {
        Path script = tempDir.resolve("fail.dsh");
        Files.writeString(script, """
                declare Broken age : notAType; end
                """);

        SplitResult result = launchSplit("", "-f", script.toString(), "--format", "json");

        assertThat(result.exitCode()).isNotZero();
        assertThat(result.stderr()).contains("\"ok\":false")
                .contains("\"source\":\"" + script + "\"")
                .contains("\"line\":1");
        assertThat(result.stderr()).doesNotStartWith(script + ":1:");
    }

    @Test
    @DisplayName("--quiet has no effect on --format json - every outcome still gets "
            + "its own JSON object, since a downstream consumer needs one per line")
    void formatJsonIgnoresQuiet() throws Exception {
        Path script = tempDir.resolve("scenario.dsh");
        Files.writeString(script, """
                declare Person name : String; age : int; end
                """);

        SplitResult result = launchSplit("", "-f", script.toString(), "--format", "json", "--quiet");

        assertThat(result.stdout()).contains("\"kind\":\"Defined\"");
    }

    @Test
    @DisplayName("an invalid --format value is rejected before any Shell is "
            + "constructed, exit 2, naming the bad value")
    void invalidFormatValueIsRejectedCleanly() throws Exception {
        Result result = launch("", "--format", "xml");

        assertThat(result.exitCode()).isEqualTo(2);
        assertThat(result.output()).contains("--format").contains("xml");
    }

    @Test
    @DisplayName("--connector-path discovers a Connector implementation through a child classloader and "
            + "reports it, without attaching (T-6, M18) - Q-12's own decision that the shaded jar keeps "
            + "its java -jar launch")
    void connectorDiscoversAndReportsWithoutAttaching() throws Exception {
        Path classes = CompiledClasses.intoDirectory(tempDir, "connector-classes", List.of(new CompiledClasses.Unit(
                "com.example.FixtureConnector", """
                package com.example;
                import java.util.Set;
                import dev.kierat.drlshell.spi.Connector;
                public final class FixtureConnector implements Connector {
                    @Override public String name() { return "fixture"; }
                    @Override public Set<Mode> supportedModes() { return Set.of(Mode.READ_ONLY); }
                    @Override public AttachResult attach(String address, Mode mode) {
                        return new AttachResult.Refused("fixture never attaches for real");
                    }
                }
                """)));
        Path serviceFile = classes.resolve("META-INF/services/dev.kierat.drlshell.spi.Connector");
        Files.createDirectories(serviceFile.getParent());
        Files.writeString(serviceFile, "com.example.FixtureConnector\n");

        SplitResult result = launchSplit("", "--connector-path", classes.toString());

        assertThat(result.exitCode()).isZero();
        assertThat(result.stdout()).contains("Discovered connector(s): fixture");
    }

    @Test
    @DisplayName("--connector-path with no registered Connector anywhere on it fails cleanly, before any driver runs")
    void connectorWithNothingRegisteredFailsCleanly() throws Exception {
        SplitResult result = launchSplit("", "--connector-path", tempDir.toString());

        assertThat(result.exitCode()).isNotZero();
        assertThat(result.stderr()).contains("no Connector implementation found");
    }

    @Test
    @DisplayName("--connector-path is a colon-separated search path: every entry is searched, and "
            + "every connector found on any of them is reported (US-42, amended 2026-09-14)")
    void connectorPathSearchesEveryEntry() throws Exception {
        Path first = fixtureConnectorDirectory("FirstConnector", "first");
        Path second = fixtureConnectorDirectory("SecondConnector", "second");

        SplitResult result = launchSplit("", "--connector-path", first + ":" + second);

        assertThat(result.exitCode()).isZero();
        assertThat(result.stdout()).contains("Discovered connector(s): first, second");
    }

    /** A connector compiled into its own directory under {@link #tempDir}, with its service file. */
    private Path fixtureConnectorDirectory(String simpleName, String connectorName) throws Exception {
        Path classes = CompiledClasses.intoDirectory(tempDir, "path-" + simpleName, List.of(
                new CompiledClasses.Unit("com.example." + simpleName, """
                package com.example;
                import java.util.Set;
                import dev.kierat.drlshell.spi.Connector;
                public final class %s implements Connector {
                    @Override public String name() { return "%s"; }
                    @Override public Set<Mode> supportedModes() { return Set.of(Mode.READ_ONLY); }
                    @Override public AttachResult attach(String address, Mode mode) {
                        return new AttachResult.Refused("fixture never attaches for real");
                    }
                }
                """.formatted(simpleName, connectorName))));
        Path serviceFile = classes.resolve("META-INF/services/dev.kierat.drlshell.spi.Connector");
        Files.createDirectories(serviceFile.getParent());
        Files.writeString(serviceFile, "com.example." + simpleName + "\n");
        return classes;
    }

    @Test
    @DisplayName("--connect attaches at startup and reports what it attached to and in which mode "
            + "(US-42's first scenario, T-7, M18)")
    void connectAttachesAtStartupAndReportsIt() throws Exception {
        Path classes = CompiledClasses.intoDirectory(tempDir, "startup-connector-classes", List.of(
                new CompiledClasses.Unit("com.example.StartupConnector", """
                package com.example;
                import java.util.Set;
                import dev.kierat.drlshell.spi.Connector;
                import dev.kierat.drlshell.spi.Engine;
                public final class StartupConnector implements Connector {
                    @Override public String name() { return "startupfixture"; }
                    @Override public Set<Mode> supportedModes() { return Set.of(Mode.READ_ONLY, Mode.READ_WRITE); }
                    @Override public AttachResult attach(String address, Mode mode) {
                        return new AttachResult.Attached(new Engine() {}, mode);
                    }
                }
                """)));
        Path serviceFile = classes.resolve("META-INF/services/dev.kierat.drlshell.spi.Connector");
        Files.createDirectories(serviceFile.getParent());
        Files.writeString(serviceFile, "com.example.StartupConnector\n");

        SplitResult result = launchSplit("", "--connector-path", classes.toString(),
                "--connect", "host:1234", "--mode", "read-only");

        assertThat(result.exitCode()).isZero();
        assertThat(result.stdout())
                .contains("Discovered connector(s): startupfixture")
                .contains("attached")
                .contains("startupfixture")
                .contains("read-only");
    }

    @Test
    @DisplayName("the engine's own configuration files survive shading")
    void engineConfigurationFilesSurvive() throws Exception {
        try (JarFile jar = new JarFile(JAR.toFile())) {
            List<String> confs = jar.stream()
                    .map(JarEntry::getName)
                    .filter(name -> name.startsWith("META-INF/kie") && name.endsWith(".conf"))
                    .toList();

            assertThat(confs)
                    .as("Drools 10 ships one distinctly named conf per module; an upgrade that "
                            + "reverted to a shared name would need an AppendingTransformer")
                    .contains("META-INF/kie.default.properties.conf",
                            "META-INF/kie.default.mvel.properties.conf");
        }
    }

    @Test
    @DisplayName("the jar's LICENSE is the repository's own Apache-2.0 text, not a dependency's")
    void licenseIsTheRepositorysOwn() throws Exception {
        assertThat(readEntry("META-INF/LICENSE")).isEqualTo(Files.readString(Path.of("..", "LICENSE")));
    }

    @Test
    @DisplayName("the jar's NOTICE opens with DRLShell's own notice and keeps every bundled one after it")
    void noticeOpensWithTheShellsOwn() throws Exception {
        String notice = readEntry("META-INF/NOTICE");

        // the transformer always writes an empty first line when it adds no header of its own
        assertThat(notice.stripLeading()).startsWith(Files.readString(Path.of("..", "NOTICE")));
        assertThat(notice).doesNotContain("DRLShell\nCopyright 2006")
                .contains("Drools :: Core").contains("The Apache Software Foundation");
    }

    @Test
    @DisplayName("THIRD-PARTY.txt names every library the jar bundles")
    void thirdPartyListNamesEveryBundledLibrary() throws Exception {
        String thirdParty = readEntry("META-INF/THIRD-PARTY.txt");

        assertThat(bundledArtifacts())
                .isNotEmpty()
                .allSatisfy(artifact -> assertThat(thirdParty).contains("(" + artifact + ":"));
    }

    @Test
    @DisplayName("every library under a licence other than Apache-2.0 has its licence text in the jar")
    void everyNonApacheLicenceTextIsBundled() throws Exception {
        List<String> groups = new ArrayList<>();
        for (String line : readEntry("META-INF/THIRD-PARTY.txt").lines().toList()) {
            Matcher m = THIRD_PARTY_LINE.matcher(line);
            if (m.matches() && !m.group(1).contains("Apache") && !m.group(1).contains("Public Domain")) {
                groups.add(m.group(2));
            }
        }

        assertThat(groups)
                .as("a new licence family needs its text in META-INF/third-party-licenses/<groupId>.txt")
                .isNotEmpty()
                .allSatisfy(group -> readEntry("META-INF/third-party-licenses/" + group + ".txt"));
    }

    /** {@code groupId:artifactId} of every bundled artifact that carries its Maven metadata, the shell's own excepted. */
    private static List<String> bundledArtifacts() throws IOException {
        try (JarFile jar = new JarFile(JAR.toFile())) {
            return jar.stream()
                    .map(JarEntry::getName)
                    .filter(name -> name.startsWith("META-INF/maven/") && name.endsWith("/pom.properties"))
                    .map(name -> name.split("/"))
                    .map(parts -> parts[2] + ":" + parts[3])
                    .filter(artifact -> !artifact.startsWith("dev.kierat:"))
                    .toList();
        }
    }

    @Test
    @DisplayName("the engine version resource is readable from inside the shaded jar")
    void versionResourceSurvives() throws Exception {
        assertThat(readEntry("drools.versions.properties")).contains("drools.version=10.");
    }

    private static String readEntry(String name) throws IOException {
        try (JarFile jar = new JarFile(JAR.toFile())) {
            JarEntry entry = jar.getJarEntry(name);
            assertThat(entry).as("jar entry %s", name).isNotNull();
            try (InputStream in = jar.getInputStream(entry)) {
                return new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
        }
    }

    /** Runs the shaded jar with the given arguments, feeding {@code stdin} and capturing all output. */
    private static Result launch(String stdin, String... args) throws Exception {
        List<String> command = new ArrayList<>(List.of(JAVA, "-jar", JAR.toString()));
        command.addAll(List.of(args));

        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        try (var toShell = process.getOutputStream()) {
            toShell.write(stdin.getBytes(StandardCharsets.UTF_8));
        }

        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        process.getInputStream().transferTo(captured);
        assertThat(process.waitFor(60, TimeUnit.SECONDS)).as("the shell must not hang").isTrue();

        return new Result(process.exitValue(), captured.toString(StandardCharsets.UTF_8));
    }

    private record Result(int exitCode, String output) {
    }

    /**
     * {@link #launch}'s sibling for the stdout-versus-stderr scenarios, which need the two streams
     * told apart - {@link #launch} deliberately merges them, correct for every story before this
     * one, wrong for this one. Both streams are drained on their own thread concurrently with
     * writing stdin, the standard {@code ProcessBuilder} precaution against a full pipe buffer
     * deadlocking the child process.
     */
    private static SplitResult launchSplit(String stdin, String... args) throws Exception {
        List<String> command = new ArrayList<>(List.of(JAVA, "-jar", JAR.toString()));
        command.addAll(List.of(args));

        Process process = new ProcessBuilder(command).start();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        Thread outPump = new Thread(() -> drain(process.getInputStream(), out));
        Thread errPump = new Thread(() -> drain(process.getErrorStream(), err));
        outPump.start();
        errPump.start();
        try (var toShell = process.getOutputStream()) {
            toShell.write(stdin.getBytes(StandardCharsets.UTF_8));
        }

        assertThat(process.waitFor(60, TimeUnit.SECONDS)).as("the shell must not hang").isTrue();
        outPump.join();
        errPump.join();

        return new SplitResult(process.exitValue(),
                out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
    }

    private static void drain(InputStream in, ByteArrayOutputStream sink) {
        try {
            in.transferTo(sink);
        } catch (IOException ignored) {
            // The process ended; whatever it had already written is what matters.
        }
    }

    private record SplitResult(int exitCode, String stdout, String stderr) {
    }
}
