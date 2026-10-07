package dev.kierat.drlshell.maven;

import static org.assertj.core.api.Assertions.assertThat;

import dev.kierat.drlshell.maven.DroolsVersionCheck.Candidate;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class DroolsVersionCheckTest {

    private static Candidate core(String version) {
        return new Candidate("org.drools", "drools-core", version);
    }

    private static Candidate kieApi(String version) {
        return new Candidate("org.kie", "kie-api", version);
    }

    @Test
    @DisplayName("a drools-core of another version is warned about, naming both versions")
    void differentCoreWarns() {
        Optional<String> warning = DroolsVersionCheck.warning("10.2.0", List.of(core("10.1.0")));

        assertThat(warning).isPresent();
        assertThat(warning.get()).contains("10.1.0").contains("10.2.0").contains("drools-core");
    }

    @Test
    @DisplayName("the same version is not warned about")
    void sameVersionIsSilent() {
        assertThat(DroolsVersionCheck.warning("10.2.0", List.of(core("10.2.0")))).isEmpty();
    }

    @Test
    @DisplayName("no Drools at all is not warned about")
    void noDroolsIsSilent() {
        assertThat(DroolsVersionCheck.warning("10.2.0",
                List.of(new Candidate("org.slf4j", "slf4j-api", "2.0.17")))).isEmpty();
        assertThat(DroolsVersionCheck.warning("10.2.0", List.of())).isEmpty();
    }

    @Test
    @DisplayName("without drools-core, a kie-api of another version is warned about")
    void kieApiIsTheFallback() {
        Optional<String> warning = DroolsVersionCheck.warning("10.2.0", List.of(kieApi("10.1.0")));

        assertThat(warning).isPresent();
        assertThat(warning.get()).contains("10.1.0").contains("10.2.0").contains("kie-api");
    }

    @Test
    @DisplayName("with both present, drools-core decides, whatever kie-api says")
    void coreDecides() {
        assertThat(DroolsVersionCheck.warning("10.2.0", List.of(kieApi("10.1.0"), core("10.2.0")))).isEmpty();
        assertThat(DroolsVersionCheck.warning("10.2.0", List.of(kieApi("10.2.0"), core("10.1.0")))).isPresent();
    }
}
