package dev.kierat.drlshell.jdi;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ServiceLoader;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import dev.kierat.drlshell.spi.Connector;

/**
 * {@code US-59}: the built-in connector's own declarations and its address grammar - everything
 * decidable without a target VM. What needs one is {@code JdiConnectorIT}.
 */
class JdiConnectorTest {

    private final Connector connector = new JdiConnector();

    @Test
    void itIsNamedForItsTransportAndOffersBothModes() {
        assertThat(connector.name()).isEqualTo("jdi");
        assertThat(connector.supportedModes())
                .containsExactlyInAnyOrder(Connector.Mode.READ_ONLY, Connector.Mode.READ_WRITE);
    }

    @Test
    @DisplayName("US-59: it is discoverable through ServiceLoader - which is the only way the "
            + "shell will ever reach it, so the provider file is part of the behaviour")
    void itIsRegisteredAsAServiceProvider() {
        assertThat(ServiceLoader.load(Connector.class))
                .as("providers registered by this module's own META-INF/services")
                .anyMatch(JdiConnector.class::isInstance);
    }

    @Test
    void anAddressThatIsNotAHostAndPortIsRefusedNamingTheExpectedShape() {
        Connector.AttachResult result = connector.attach("not-an-address", Connector.Mode.READ_ONLY);

        assertThat(result).isInstanceOfSatisfying(Connector.AttachResult.Refused.class,
                refused -> assertThat(refused.reason()).contains("<host>:<port>"));
    }

    @Test
    void aPortThatIsNotANumberIsRefusedWithoutOpeningAnything() {
        Connector.AttachResult result = connector.attach("localhost:eight-thousand", Connector.Mode.READ_ONLY);

        assertThat(result).isInstanceOfSatisfying(Connector.AttachResult.Refused.class,
                refused -> assertThat(refused.reason()).contains("eight-thousand"));
    }

    @Test
    void aPortOutsideTheLegalRangeIsRefused() {
        assertThat(connector.attach("localhost:70000", Connector.Mode.READ_ONLY))
                .isInstanceOf(Connector.AttachResult.Refused.class);
        assertThat(connector.attach("localhost:0", Connector.Mode.READ_ONLY))
                .isInstanceOf(Connector.AttachResult.Refused.class);
    }

    @Test
    @DisplayName("US-59: a bare port means 127.0.0.1 - the shape a JDWP transport listening "
            + "locally actually takes; proved by the refusal naming that host, since nothing is "
            + "listening on it here")
    void aBarePortMeansLoopback() {
        Connector.AttachResult result = connector.attach("59999", Connector.Mode.READ_ONLY);

        assertThat(result).isInstanceOfSatisfying(Connector.AttachResult.Refused.class,
                refused -> assertThat(refused.reason()).contains("127.0.0.1:59999"));
    }
}
