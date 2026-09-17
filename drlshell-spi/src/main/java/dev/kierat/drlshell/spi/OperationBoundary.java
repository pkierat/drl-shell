package dev.kierat.drlshell.spi;

/**
 * {@code M24 T-4}'s {@code d-trigger}: which moment in the engine's own operation cycle
 * {@link Engine#await} arms against - one of the five constants Drools' own {@code
 * ReteEvaluator$InternalOperationType} actually has ({@link OperationType}), at one of the two
 * phases a bracketed operation offers ({@link Phase}). Read off the Drools 10.2.0 sources rather
 * than assumed ({@code P-3}) - there is no {@code QUERY} type, because a query is not one of the
 * five bracketed operations, and this vocabulary does not invent an anchor for it.
 *
 * <p>{@code Phase.BEFORE} is parsed everywhere {@code --before} is accepted, but {@code
 * JdiEngine.await} refuses it until {@code T-8} measures invocation safety at that phase -
 * {@code d-after-first}'s own "the syntax never changes under an author; only the refusal goes
 * away."
 */
public record OperationBoundary(OperationType type, Phase phase) {

    public enum OperationType { FIRE, INSERT, UPDATE, DELETE, SET_GLOBAL }

    public enum Phase { BEFORE, AFTER }
}
