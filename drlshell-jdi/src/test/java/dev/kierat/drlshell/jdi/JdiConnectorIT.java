package dev.kierat.drlshell.jdi;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;

import dev.kierat.drlshell.jdi.fixture.FixtureServiceExtension;
import dev.kierat.drlshell.jdi.fixture.FixtureServiceHandle;
import dev.kierat.drlshell.spi.Connector;
import dev.kierat.drlshell.spi.Engine;
import dev.kierat.drlshell.spi.Primitive;

/**
 * {@code US-59}'s first, third and fourth scenarios, against the real fixture service - the same
 * JVM under {@code -agentlib:jdwp} every other IT in this module attaches to, reached here
 * through the {@code Connector} SPI rather than through {@link JdiAttachment} directly.
 */
@ExtendWith(FixtureServiceExtension.class)
@Timeout(value = 60, unit = TimeUnit.SECONDS)
class JdiConnectorIT {

    private final Connector connector = new JdiConnector();

    @Test
    @DisplayName("US-59: it attaches to a real service and the engine it answers with reads that "
            + "service's own working memory")
    void itAttachesAndReads(FixtureServiceHandle handle) {
        Connector.AttachResult result =
                connector.attach("127.0.0.1:" + handle.port(), Connector.Mode.READ_ONLY);

        assertThat(result).isInstanceOf(Connector.AttachResult.Attached.class);
        Connector.AttachResult.Attached attached = (Connector.AttachResult.Attached) result;
        assertThat(attached.mode()).isEqualTo(Connector.Mode.READ_ONLY);
        Engine engine = attached.engine();
        try {
            assertThat(engine.supports(Primitive.FACTS)).isTrue();
            assertThat(engine.describe()).isPresent();
            assertThat(engine.facts(null)).isNotEmpty();
        } finally {
            engine.close();
        }
    }

    /*
     * One attach per fixture process: the JDWP agent's own server socket accepts a single
     * debugger connection and stops listening once it detaches, so the two modes are two test
     * methods (each given its own service by FixtureServiceExtension) rather than two attaches
     * in one - measured here, as a "connection refused" on the second attach.
     */

    @Test
    @DisplayName("US-59: a read-write attachment offers the six writes M20 shipped, and nothing "
            + "this machinery never implemented")
    void aReadWriteAttachmentOffersTheImplementedWrites(FixtureServiceHandle handle) {
        Engine engine = attachedEngine(handle, Connector.Mode.READ_WRITE);
        try {
            assertThat(engine.supports(Primitive.INSERT)).isTrue();
            assertThat(engine.supports(Primitive.FIRE)).isTrue();
            assertThat(engine.supports(Primitive.SET_GLOBAL)).isTrue();
            assertThat(engine.supports(Primitive.INSTALL)).isFalse();
        } finally {
            engine.close();
        }
    }

    @Test
    @DisplayName("US-59: a read-only attachment through the same connector offers no write at "
            + "all - the mode is what separates them, not the connector")
    void aReadOnlyAttachmentOffersNoWrite(FixtureServiceHandle handle) {
        Engine engine = attachedEngine(handle, Connector.Mode.READ_ONLY);
        try {
            assertThat(engine.supports(Primitive.INSERT)).isFalse();
            assertThat(engine.supports(Primitive.FIRE)).isFalse();
            assertThat(engine.supports(Primitive.FACTS)).isTrue();
        } finally {
            engine.close();
        }
    }

    private Engine attachedEngine(FixtureServiceHandle handle, Connector.Mode mode) {
        Connector.AttachResult result = connector.attach("127.0.0.1:" + handle.port(), mode);
        assertThat(result).isInstanceOf(Connector.AttachResult.Attached.class);
        return ((Connector.AttachResult.Attached) result).engine();
    }

    @Test
    @DisplayName("US-59's fourth scenario: an address nothing is listening on is an ordinary "
            + "refusal carrying the transport's own reason, never an exception")
    void anAddressNothingIsListeningOnIsRefused() {
        Connector.AttachResult result = connector.attach("127.0.0.1:59998", Connector.Mode.READ_ONLY);

        assertThat(result).isInstanceOfSatisfying(Connector.AttachResult.Refused.class,
                refused -> assertThat(refused.reason()).contains("127.0.0.1:59998"));
    }
}
