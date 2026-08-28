package dev.kierat.drlshell;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Guards the distributable artifact (US-32).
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
    @DisplayName("the jar starts, prints a banner and exits 0 on end of input")
    void jarStartsAndExitsCleanly() throws Exception {
        Result result = launch("/exit\n");

        assertThat(result.exitCode()).isZero();
        assertThat(result.output())
                .contains("DRLShell")
                .contains(DrlShell.PROMPT.strip());
    }

    @Test
    @DisplayName("T9's first failing test: declaring a type through the packaged jar prints "
            + "the US-07 confirmation and exits 0 — the continuation prompt while buffering, "
            + "the ordinary prompt once submitted")
    void declaringATypePrintsTheUs07ConfirmationThroughTheJar() throws Exception {
        Result result = launch("declare Person\n    name : String\n    age  : int\nend\n/exit\n");

        assertThat(result.exitCode()).isZero();
        assertThat(result.output())
                .contains(DrlShell.CONTINUATION_PROMPT.strip())
                .contains("Declared type Person(name: String, age: int)");
    }

    @Test
    @DisplayName("a rejected snippet reports the error and the session is still usable "
            + "afterwards — P-6, exercised against the jar, not only the classpath")
    void aRejectedSnippetReportsTheErrorAndTheJarKeepsRunning() throws Exception {
        Result result = launch("""
                declare Dog extends Mammal
                    breed : String
                end
                declare Person
                    name : String
                end
                /exit
                """);

        assertThat(result.exitCode()).isZero();
        assertThat(result.output())
                .contains("Error:")
                .contains("Declared type Person(name: String)");
    }

    @Test
    @DisplayName("--drl is accepted but not implemented, and fails rather than being "
            + "silently ignored (P-7, P-11)")
    void unimplementedOptionsFailRatherThanBeingIgnored() throws Exception {
        Result result = launch("", "--drl", "irrelevant.drl");

        assertThat(result.exitCode()).isNotZero();
        assertThat(result.output()).contains("--drl").contains("not implemented");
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
}
