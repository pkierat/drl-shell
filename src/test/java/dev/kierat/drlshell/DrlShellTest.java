package dev.kierat.drlshell;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class DrlShellTest {

    @Test
    @DisplayName("the banner names the shell, the engine and the running Java release (US-01)")
    void bannerNamesShellEngineAndJava() {
        assertThat(DrlShell.banner())
                .contains("DRLShell")
                .contains("/help")
                .contains("/exit")
                // the running JVM, not the compilation target: the project needs 21 or newer
                // (maven.compiler.release plus the enforcer), so pinning a literal here would
                // fail on any newer JDK without anything actually being wrong
                .contains("Java " + Runtime.version().feature());
    }

    @Test
    @DisplayName("the engine version is resolvable from the packaged kie-api")
    void droolsVersionIsResolvable() {
        assertThat(DrlShell.droolsVersion()).isNotEqualTo("unknown").startsWith("10.");
    }
}
