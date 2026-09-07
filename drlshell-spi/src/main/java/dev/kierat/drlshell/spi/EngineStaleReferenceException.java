package dev.kierat.drlshell.spi;

/**
 * {@code d-stale} (T-10, M18), {@code US-42}'s last scenario: {@code ref} names a generation
 * this engine no longer holds - {@code C-21} locally ("a fact handle from a discarded session")
 * and "the server restarted" remotely are the same failure shape, and both must be reported this
 * way rather than read as an ordinary retracted fact. Thrown only when {@link FactRef}'s own
 * generation genuinely mismatches the engine's current one; an id that was never minted at all,
 * or was retracted within the <em>current</em> generation, is still the ordinary decline
 * ({@code Optional.empty()}/{@code false}) every other unresolved reference already answers
 * with.
 */
public final class EngineStaleReferenceException extends RuntimeException {

    public EngineStaleReferenceException(String message) {
        super(message);
    }
}
