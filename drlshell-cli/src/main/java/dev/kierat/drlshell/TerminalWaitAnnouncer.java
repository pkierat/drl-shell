package dev.kierat.drlshell;

import org.jline.terminal.Terminal;

/**
 * The real {@link WaitAnnouncer}: writes straight to the terminal and flushes, the identical
 * shape {@code TerminalEditorInvoker} already has for a synchronous, blocking operation that
 * needs to show something on screen before it returns. Printed before {@code Waits.applying}'s
 * own blocking {@code work.get()} runs, never after - a line saying "waiting" that only appears
 * once the wait is already over would be worse than no line at all.
 */
final class TerminalWaitAnnouncer implements WaitAnnouncer {

    private final Terminal terminal;

    TerminalWaitAnnouncer(Terminal terminal) {
        this.terminal = terminal;
    }

    @Override
    public void announce(String message) {
        terminal.writer().println(message);
        terminal.writer().flush();
    }
}
