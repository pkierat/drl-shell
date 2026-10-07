package dev.kierat.drlshell.maven;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;

class ClasspathSelectionTest {

    private static final List<String> RUNTIME = List.of("target/classes", "b.jar", "a.jar", "b.jar");
    private static final List<String> TEST = List.of("target/test-classes", "target/classes", "b.jar", "a.jar", "b.jar");

    @Test
    void runtimeScopeReturnsTheRuntimeElementsInOrder() {
        assertThat(ClasspathSelection.select("runtime", RUNTIME, TEST)).containsExactlyElementsOf(RUNTIME);
    }

    @Test
    void testScopeReturnsTheTestElementsInOrder() {
        assertThat(ClasspathSelection.select("test", RUNTIME, TEST)).containsExactlyElementsOf(TEST);
    }

    @Test
    void anUnknownScopeIsRefusedNamingTheValueAndTheAcceptedOnes() {
        assertThatThrownBy(() -> ClasspathSelection.select("compile", RUNTIME, TEST))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("compile")
                .hasMessageContaining("runtime")
                .hasMessageContaining("test");
    }
}
