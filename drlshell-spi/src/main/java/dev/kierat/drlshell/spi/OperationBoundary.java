package dev.kierat.drlshell.spi;

/**
 * Which moment in the engine's own operation cycle {@link Engine#await} arms against: one of the
 * five bracketed operation types ({@link OperationType}), at one of the two phases a bracketed
 * operation offers ({@link Phase}). There is no {@code QUERY} type, because a query is not one of
 * the five bracketed operations.
 */
public record OperationBoundary(OperationType type, Phase phase) {

    public enum OperationType { FIRE, INSERT, UPDATE, DELETE, SET_GLOBAL }

    public enum Phase { BEFORE, AFTER }
}
