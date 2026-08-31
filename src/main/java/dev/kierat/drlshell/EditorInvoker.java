package dev.kierat.drlshell;

/**
 * Hands text to an external editor and reports what came back (US-13). Deliberately free of
 * any JLine or {@code Process} type in its own signature — {@code Shell} holds an {@code
 * Optional} of one, never a {@code Terminal} (D-7) — so that {@code EditCommand} stays a
 * plain {@code ShellCommand} like every other one in this project. {@code Shell} starts with
 * none at all; only {@code DrlShell.runInteractive} calls {@code
 * Shell.enableInteractiveEditing} to wire in a real {@code TerminalEditorInvoker}, so a
 * script or a startup option — which never has a terminal to suspend — degrades cleanly
 * (P-9, US-35's "Interactive-only commands degrade cleanly") with no special-casing at
 * either call site.
 */
@FunctionalInterface
interface EditorInvoker {

    EditResult invoke(String initialText);
}
