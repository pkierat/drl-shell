package dev.kierat.drlshell.jdi;

/**
 * What {@link JdiAttachment#attach} answers - the transport's own two-way vocabulary, mirroring
 * {@code Connector.AttachResult}'s shape one level below it: a {@link Connector} built on this
 * machinery - {@link JdiConnector} - translates one into the other, adding nothing of its own.
 * The machinery below it never uses {@code Connector}, only the exception types every read and
 * write primitive throws.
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
