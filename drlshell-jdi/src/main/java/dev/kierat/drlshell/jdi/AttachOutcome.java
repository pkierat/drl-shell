package dev.kierat.drlshell.jdi;

/**
 * What {@link JdiAttachment#attach} answers - the transport's own two-way vocabulary, mirroring
 * {@code Connector.AttachResult}'s shape one level below it: a {@link Connector} built on this
 * machinery translates one into the other, adding nothing of its own ({@code d-strings}: this
 * module does not depend on {@code drlshell-spi}'s {@code Connector} at all, only on the
 * exception types every later read/write primitive throws).
 */
public sealed interface AttachOutcome {

    /** The transport's two ends, opened. */
    record Attached(JdiAttachment attachment) implements AttachOutcome {}

    /**
     * {@code reason} names why - a closed port, more than one session instance, a read-only
     * connection, or a session that does not maintain {@code opCounter} at all
     * ({@code isThreadSafe()} false). Never a thrown exception: an ordinary refusal is not
     * exceptional.
     */
    record Refused(String reason) implements AttachOutcome {}
}
