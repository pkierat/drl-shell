package dev.kierat.drlshell;

/**
 * {@code M24 T-3}: shows an author a wait is in progress, the exact reason {@link EditorInvoker}
 * exists - free of any JLine or {@code Terminal} type in its own signature, so that {@code
 * command.Waits} stays as plain as every other collaborator in that package. {@code ShellContext}
 * starts with none at all, exactly as it starts with no {@link EditorInvoker}; only {@code
 * DrlShell.runInteractive} wires in a real {@code TerminalWaitAnnouncer}, so a script - which
 * never has a terminal to write to, and whose own default wait is never {@code forever} in the
 * first place - degrades to silence rather than needing a special case at either call site.
 */
@FunctionalInterface
public interface WaitAnnouncer {

    void announce(String message);
}
