package dev.kierat.drlshell.spi;

/**
 * What {@link Engine#await} answers. {@code TRIGGERED} means the target is held right now, and
 * the caller must eventually call {@link Engine#resume()} to release it; {@code NOT_TRIGGERED}
 * means the deadline elapsed with the boundary never reached, and nothing is held - the default
 * every unsupported {@link Engine#await} answers with, since declining and "waited, nothing
 * happened" report the identical thing to a caller that never checked {@link
 * Engine#supports(Primitive)} first.
 */
public enum AwaitResult {
    TRIGGERED,
    NOT_TRIGGERED
}
