package dev.kierat.drlshell.spi;

import java.util.Set;

/**
 * What attaches an {@link Engine} to a rule engine's session running somewhere this shell did
 * not build it - {@code Q-12}'s own decision: a connector is somebody else's jar, discovered
 * through {@link java.util.ServiceLoader} over a child classloader this shell builds for the
 * purpose ({@code --connector-path <path>[:<path>...]}, never {@code SessionClassLoader} - {@code C-18}'s own
 * append-only domain classpath is not the plugin mechanism).
 *
 * <p><b>This repository ships one connector, and it is deliberately generic</b> ({@code Q-14} as
 * amended by {@code US-59}): {@code JdiConnector}, in {@code drlshell-jdi}, attaches over JDI
 * to any target it can read as {@code host:port} and declares every {@link Primitive}, leaving
 * that module's own capability computation to narrow the claim. A connector that knows something
 * about the <em>service</em> - that it must never be written to, that it sits behind a tunnel -
 * is still somebody else's jar, which is what this interface is for. The acceptance suites here
 * still run against a fake connector, which proves this shell behaves correctly against
 * <em>an</em> SPI implementation and nothing about any real one.
 *
 * <p>Every method here mirrors {@link Engine}'s own guarded-call discipline ({@code Q-7}): no
 * version handshake, an old connector simply fails when this shell calls a primitive whose
 * signature changed, guarded at the same call site {@link Engine}'s own primitives are.
 */
public interface Connector {

    /**
     * A short, human-facing name for what this connector attaches to - reported alongside a
     * successful attachment and in any refusal, so an author juggling several sessions knows
     * which kind of thing each one is ({@code US-42}'s first scenario: "the shell reports what
     * it attached to").
     */
    String name();

    /**
     * Every {@link Mode} this connector can offer at all, before any particular address is even
     * named - {@code Q-8}'s own decision that the mode is chosen from what the connector
     * declares, never assumed. Never empty for a connector with anything to offer; an empty set
     * here is indistinguishable from "this connector never attaches to anything," which is a
     * connector's own business to declare honestly.
     */
    Set<Mode> supportedModes();

    /**
     * Attempts to attach to {@code address} in {@code mode} - the connector's own business how to
     * interpret {@code address} (a host:port, a process id, a socket path); this interface makes
     * no assumption about its shape. Never throws for an ordinary refusal - {@code
     * AttachResult.Refused} is the vocabulary for "no", including a {@code mode} this
     * connector's {@link #supportedModes()} does not list, a service with more than one user
     * already (this SPI's sessions are stateful-and-single-user only), or an address that
     * resolves to nothing.
     */
    AttachResult attach(String address, Mode mode);

    /** {@code Q-8}: read-only or read-write, chosen when the connection is made. */
    enum Mode { READ_ONLY, READ_WRITE }

    /** What {@link #attach} answers. */
    sealed interface AttachResult {
        /** {@code engine} is ready to use, in the {@link Mode} it was attached under. */
        record Attached(Engine engine, Mode mode) implements AttachResult {}

        /** {@code reason} is shown to the author verbatim - never rendered as an internal error. */
        record Refused(String reason) implements AttachResult {}
    }
}
