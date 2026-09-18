package dev.kierat.drlshell.spi;

/**
 * {@code ref} names a generation this engine no longer holds - a discarded local session and a
 * remote server restart are the same failure shape, and both must be reported this way rather
 * than read as an ordinary retracted fact. Thrown only when {@link FactRef}'s own generation
 * genuinely mismatches the engine's current one; an id that was never minted at all, or was
 * retracted within the <em>current</em> generation, is still the ordinary decline
 * ({@code Optional.empty()}/{@code false}) every other unresolved reference already answers with.
 */
public final class EngineStaleReferenceException extends RuntimeException {

    public EngineStaleReferenceException(String message) {
        super(message);
    }
}
