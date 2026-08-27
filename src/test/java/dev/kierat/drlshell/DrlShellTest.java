package dev.kierat.drlshell;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class DrlShellTest {

    @Test
    @DisplayName("the banner names the shell, the engine and the Java release (US-01)")
    void bannerNamesShellEngineAndJava() {
        assertThat(DrlShell.banner())
                .contains("DRLShell")
                .contains("Java 21")
                .contains("/help")
                .contains("/exit");
    }

    @Test
    @DisplayName("the engine version is resolvable from the packaged kie-api")
    void droolsVersionIsResolvable() {
        assertThat(DrlShell.droolsVersion()).isNotEqualTo("unknown").startsWith("10.");
    }
}
