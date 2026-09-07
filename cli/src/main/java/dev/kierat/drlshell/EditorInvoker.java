package dev.kierat.drlshell;

/**
 * Hands text to an external editor and reports what came back. Deliberately free of any JLine
 * or {@code Process} type in its own signature - {@code Shell} holds an {@code Optional} of
 * one, never a {@code Terminal} - so that {@code EditCommand} stays a plain
 * {@code ShellCommand} like every other one in this codebase. {@code Shell} starts with none
 * at all; only {@code DrlShell.runInteractive} calls {@code Shell.enableInteractiveEditing}
 * to wire in a real {@code TerminalEditorInvoker}, so a script or a startup option - which
 * never has a terminal to suspend - degrades cleanly, with no special-casing at either call
 * site.
 */
@FunctionalInterface
public interface EditorInvoker {

    EditResult invoke(String initialText);
}
