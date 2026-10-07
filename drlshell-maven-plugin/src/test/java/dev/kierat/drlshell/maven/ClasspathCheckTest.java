package dev.kierat.drlshell.maven;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ClasspathCheckTest {

    private static final String MAIN = "/p/target/classes";
    private static final String TEST = "/p/target/test-classes";

    private static ClasspathCheck.Outcome check(String scope, List<String> classpath, boolean mainSources,
            boolean testSources, String... onDisk) {
        Set<String> present = Set.of(onDisk);
        return ClasspathCheck.check(scope, classpath, MAIN, TEST, mainSources, testSources, present::contains);
    }

    @Test
    void everythingPresentIsPassedOnUntouched() {
        List<String> cp = List.of(TEST, MAIN, "/r/b.jar", "/r/a.jar", "/r/b.jar");

        ClasspathCheck.Outcome outcome = check("test", cp, true, true, TEST, MAIN, "/r/b.jar", "/r/a.jar");

        assertThat(outcome.refusal()).isNull();
        assertThat(outcome.entries()).containsExactlyElementsOf(cp);
        assertThat(outcome.leftOut()).isEmpty();
    }

    @Test
    void mainSourcesWithoutOutputDirectoryAreRefusedNamingTheDirectoryAndTheCommand() {
        ClasspathCheck.Outcome outcome = check("runtime", List.of(MAIN, "/r/a.jar"), true, false, "/r/a.jar");

        assertThat(outcome.refusal()).contains(MAIN).contains("mvn compile drlshell:run");
        assertThat(outcome.entries()).isNull();
    }

    @Test
    void testScopeWithTestSourcesButNoTestOutputIsRefusedNamingTheDirectoryAndTheCommand() {
        ClasspathCheck.Outcome outcome = check("test", List.of(TEST, MAIN), true, true, MAIN);

        assertThat(outcome.refusal()).contains(TEST)
                .contains("mvn test-compile drlshell:run -Ddrlshell.scope=test");
    }

    @Test
    void runtimeScopeNeverChecksTheTestOutputDirectory() {
        ClasspathCheck.Outcome outcome = check("runtime", List.of(MAIN), true, true, MAIN);

        assertThat(outcome.refusal()).isNull();
        assertThat(outcome.entries()).containsExactly(MAIN);
        assertThat(outcome.leftOut()).isEmpty();
    }

    @Test
    void anAbsentDirectoryTheProjectNeverProducesIsLeftOutAndNamed() {
        ClasspathCheck.Outcome outcome = check("test", List.of(TEST, MAIN, "/r/a.jar"), true, false, MAIN, "/r/a.jar");

        assertThat(outcome.refusal()).isNull();
        assertThat(outcome.entries()).containsExactly(MAIN, "/r/a.jar");
        assertThat(outcome.leftOut()).containsExactly(TEST);
    }

    @Test
    void aProjectWithNoSourcesAtAllLeavesOutItsOutputDirectory() {
        ClasspathCheck.Outcome outcome = check("runtime", List.of(MAIN, "/r/a.jar", "/r/b.jar"), false, false,
                "/r/a.jar", "/r/b.jar");

        assertThat(outcome.refusal()).isNull();
        assertThat(outcome.entries()).containsExactly("/r/a.jar", "/r/b.jar");
        assertThat(outcome.leftOut()).containsExactly(MAIN);
    }

    @Test
    void orderAndDuplicatesOfWhatRemainsAreUnchanged() {
        ClasspathCheck.Outcome outcome = check("test", List.of("/r/b.jar", TEST, "/r/a.jar", "/r/b.jar", MAIN), false,
                false, "/r/b.jar", "/r/a.jar");

        assertThat(outcome.entries()).containsExactly("/r/b.jar", "/r/a.jar", "/r/b.jar");
        assertThat(outcome.leftOut()).containsExactly(TEST, MAIN);
    }
}
