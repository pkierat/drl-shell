package dev.kierat.drlshell.maven;

import org.apache.maven.plugin.logging.Log;
import sun.misc.Signal;
import sun.misc.SignalHandler;

/**
 * Makes Maven's own JVM ignore Ctrl-C for as long as the shell child lives.
 *
 * <p>A terminal sends SIGINT to the whole foreground process group, so Maven receives every
 * Ctrl-C the shell does. Without this handler Maven exits on the first one, the shell it leaves
 * behind loses its parent and crashes, and the terminal is left in raw mode. With it, only the
 * shell reacts to the key, exactly as when it is started by hand, and Maven is still there when
 * the shell ends.
 *
 * <p>{@code sun.misc.Signal} is an unsupported JDK API, and the only one that replaces a signal
 * handler; this is the one place it is used. The handler is process-wide, which is the intent.
 */
final class InterruptIgnoring {

    /** What {@link #install} changed, so that {@link WhileRunning#restore} can undo exactly that. */
    static final class WhileRunning {
        private final Signal signal;
        private final SignalHandler previous;

        private WhileRunning(Signal signal, SignalHandler previous) {
            this.signal = signal;
            this.previous = previous;
        }

        void restore() {
            if (signal != null) {
                Signal.handle(signal, previous);
            }
        }
    }

    private InterruptIgnoring() {}

    /** Never throws: on a platform without the signal the shell simply shares Maven's Ctrl-C. */
    static WhileRunning install(Log log) {
        try {
            Signal signal = new Signal("INT");
            SignalHandler previous = Signal.handle(signal, sig -> { });
            return new WhileRunning(signal, previous);
        } catch (RuntimeException | LinkageError e) {
            log.debug("Ctrl-C is not redirected away from Maven: " + e);
            return new WhileRunning(null, null);
        }
    }
}
