package dev.kierat.drlshell;

/**
 * What happened when an {@link EditorInvoker} tried to hand text to an external editor
 * (US-13). Three shapes, not a boolean plus a string, because {@code EditCommand} treats
 * each one differently: {@link Edited} triggers a resubmission, {@link Unchanged} triggers
 * nothing, and {@link Unavailable} preserves whatever was pending exactly as it was.
 */
sealed interface EditResult {

    /** The editor exited and the file's content differs from what it was given. */
    record Edited(String content) implements EditResult {}

    /** The editor exited but the file's content is byte-for-byte what it was given. */
    record Unchanged() implements EditResult {}

    /** No candidate editor command could even be launched. */
    record Unavailable(String reason) implements EditResult {}
}
