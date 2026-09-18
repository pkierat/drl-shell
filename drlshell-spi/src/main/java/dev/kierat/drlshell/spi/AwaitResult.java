package dev.kierat.drlshell.spi;

/**
 * What {@link Engine#await} answers. {@code TRIGGERED} means the target is held right now, and
 * the caller must eventually call {@link Engine#resume()} to release it. {@code NOT_TRIGGERED}
 * means the deadline elapsed with the boundary never reached, and nothing is held - also what an
 * engine that does not support {@code await} answers by default.
 */
public enum AwaitResult {
    TRIGGERED,
    NOT_TRIGGERED
}
