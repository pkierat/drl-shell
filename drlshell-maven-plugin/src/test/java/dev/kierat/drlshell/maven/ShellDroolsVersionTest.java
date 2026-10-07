package dev.kierat.drlshell.maven;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import org.apache.maven.plugin.MojoExecutionException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class ShellDroolsVersionTest {

    private static ByteArrayInputStream of(String text) {
        return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    @DisplayName("a filtered resource yields its version")
    void filtered() throws Exception {
        assertThat(ShellDroolsVersion.parse(of("drools.version=10.2.0\n"))).isEqualTo("10.2.0");
    }

    @Test
    @DisplayName("a missing resource, an unfiltered one and an empty one are each refused")
    void refused() {
        assertThatThrownBy(() -> ShellDroolsVersion.parse(null))
                .isInstanceOf(MojoExecutionException.class).hasMessageContaining("missing");
        assertThatThrownBy(() -> ShellDroolsVersion.parse(of("drools.version=${drools.version}\n")))
                .isInstanceOf(MojoExecutionException.class).hasMessageContaining("never filtered");
        assertThatThrownBy(() -> ShellDroolsVersion.parse(of("other=1\n")))
                .isInstanceOf(MojoExecutionException.class).hasMessageContaining("no drools.version");
    }

    @Test
    @DisplayName("the resource this build packages carries the version the shell is built with")
    void thePackagedResourceIsFiltered() throws Exception {
        assertThat(ShellDroolsVersion.read()).matches("\\d+\\.\\d+\\.\\d+.*");
    }
}
