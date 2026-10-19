package dev.kierat.drlshell.jdi;

import java.time.Duration;
import java.util.EnumSet;
import java.util.Set;

import dev.kierat.drlshell.spi.Connector;
import dev.kierat.drlshell.spi.Primitive;

/**
 * {@code US-59}: the built-in, generic connector - a {@link Connector} over this module's own JDI
 * machinery, discovered by {@link java.util.ServiceLoader} straight from this jar, so attaching to
 * a service running under {@code -agentlib:jdwp} costs a connector path rather than a project.
 *
 * <pre>{@code
 * java -jar drlshell.jar --connector-path /path/to/drlshell-jdi-<version>.jar
 * drl> /connect localhost:8000 --mode read-only
 * }</pre>
 *
 * <p><b>This does not reopen the decision that keeps concrete connectors out of this
 * repository.</b> That decision's own line is drawn at <em>who knows the service</em>: a
 * connector that knows this particular service must never be written to, or that its session is
 * reachable only through a tunnel, is service-specific knowledge and is still somebody else's
 * jar. This one knows nothing of the kind and says so - it declares every {@link Primitive} and
 * lets {@link Capability}'s own {@code declared ∩ possible} narrow that to what the transport can
 * actually perform. Declaring everything is the honest maximum for a connector with no service
 * knowledge; a connector that knew something would declare less.
 *
 * <p><b>It adds no wording of its own to a refusal.</b> Every {@link AttachOutcome.Refused} the
 * preflight produces - no session class loaded, more than one instance, {@code
 * isThreadSafe()=false}, a connection that cannot be modified - passes through verbatim, because
 * the transport is what knows why it said no. What this class refuses on its own account is an
 * address it cannot read, and only that.
 */
public final class JdiConnector implements Connector {

    /**
     * How long the socket attach itself may take. Deliberately not the park timeout ({@code
     * JdiAttachment.DEFAULT_PARK_TIMEOUT}): connecting to a JDWP port is a network round trip a
     * person is waiting on, while a park is a wait for the target to become quiescent.
     */
    public static final Duration DEFAULT_CONNECT_TIMEOUT = Duration.ofSeconds(10);

    private static final String ADDRESS_SHAPE =
            "an address for the jdi connector is <host>:<port>, or a bare <port> meaning 127.0.0.1";

    private final Duration connectTimeout;

    /** The no-argument constructor {@link java.util.ServiceLoader} needs. */
    public JdiConnector() {
        this(DEFAULT_CONNECT_TIMEOUT);
    }

    /** For a caller composing this connector directly - a test, or a connector built around it. */
    public JdiConnector(Duration connectTimeout) {
        this.connectTimeout = connectTimeout;
    }

    @Override
    public String name() {
        return "jdi";
    }

    /**
     * Both, since {@code M20}'s own {@code T-10} shipped six write primitives and {@code US-59}
     * put them into {@link Capability}'s {@code possible} set. What any one attachment actually
     * offers is still {@code declared ∩ possible(mode)}, which is why this set is about the
     * connector and not about the attachment.
     */
    @Override
    public Set<Mode> supportedModes() {
        return EnumSet.allOf(Mode.class);
    }

    @Override
    public AttachResult attach(String address, Mode mode) {
        Endpoint endpoint;
        try {
            endpoint = Endpoint.parse(address);
        } catch (IllegalArgumentException e) {
            return new AttachResult.Refused(e.getMessage());
        }

        AttachOutcome outcome = JdiAttachment.attach(endpoint.host(), endpoint.port(), connectTimeout);
        return switch (outcome) {
            case AttachOutcome.Refused(var reason) -> new AttachResult.Refused(reason);
            case AttachOutcome.Attached(var attachment) -> new AttachResult.Attached(
                    new JdiEngine(attachment, EnumSet.allOf(Primitive.class), capabilityMode(mode)), mode);
        };
    }

    private static Capability.Mode capabilityMode(Mode mode) {
        return mode == Mode.READ_WRITE ? Capability.Mode.READ_WRITE : Capability.Mode.READ_ONLY;
    }

    /**
     * What a JDWP socket transport listens on, and the whole of what {@link JdiAttachment#attach}
     * accepts. Process attach by pid and shared memory are different JDI connectors with
     * different arguments - new transport machinery rather than new connector code - so an
     * address in either of those shapes is refused here rather than guessed at.
     */
    private record Endpoint(String host, int port) {

        private static final String LOOPBACK = "127.0.0.1";

        static Endpoint parse(String address) {
            if (address == null || address.isBlank()) {
                throw new IllegalArgumentException("no address given - " + ADDRESS_SHAPE);
            }
            String trimmed = address.strip();
            int separator = trimmed.lastIndexOf(':');
            String host = separator < 0 ? LOOPBACK : hostOf(trimmed.substring(0, separator));
            String portText = separator < 0 ? trimmed : trimmed.substring(separator + 1);
            return new Endpoint(host, portOf(portText, address));
        }

        /** A bracketed IPv6 literal loses its brackets; anything else, including blank, is as written. */
        private static String hostOf(String host) {
            if (host.startsWith("[") && host.endsWith("]") && host.length() > 2) {
                return host.substring(1, host.length() - 1);
            }
            return host.isBlank() ? LOOPBACK : host;
        }

        private static int portOf(String portText, String address) {
            int port;
            try {
                port = Integer.parseInt(portText);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException(
                        "'" + portText + "' is not a port number in address '" + address + "' - " + ADDRESS_SHAPE);
            }
            if (port < 1 || port > 65535) {
                throw new IllegalArgumentException(
                        "port " + port + " is outside 1-65535 in address '" + address + "' - " + ADDRESS_SHAPE);
            }
            return port;
        }
    }
}
