package dev.kierat.drlshell;

/**
 * What happened when an {@link EditorInvoker} tried to hand text to an external editor.
 * Four shapes, not a boolean plus a string, because {@code EditCommand} treats each one
 * differently: {@link Edited} triggers a resubmission, {@link Unchanged} triggers nothing,
 * {@link Unavailable} preserves whatever was pending exactly as it was, and {@link Abandoned}
 * discards the editor's work on the author's own say-so.
 *
 * <p>{@link Abandoned} carries no content, and that is the point of it being a fourth shape
 * rather than a flag on {@link Edited}: a caller that must not resubmit is unable to reach the
 * text at all, rather than trusted to check a boolean first.
 */
public sealed interface EditResult {

    /** The editor exited and the file's content differs from what it was given. */
    record Edited(String content) implements EditResult {}

    /** The editor exited but the file's content is byte-for-byte what it was given. */
    record Unchanged() implements EditResult {}

    /** No candidate editor command could even be launched. */
    record Unavailable(String reason) implements EditResult {}

    /**
     * The editor launched and exited non-zero - {@code vim}'s {@code :cq}, or a crash. The edit
     * is abandoned whether or not the text changed: the author's answer was about the edit, not
     * about the diff, so the comparison that produces {@link Unchanged} is never consulted.
     */
    record Abandoned(int exitStatus) implements EditResult {}
}
