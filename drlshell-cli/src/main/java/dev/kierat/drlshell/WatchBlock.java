package dev.kierat.drlshell;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * {@code M24 T-7} (US-62): accumulates a {@code /watch ... /end} block's own command lines
 * across several {@link Shell#execute} calls - {@link SnippetBuffer}'s own mirror image, one
 * pending-buffer slot of its own rather than a reuse of that one, since the two accept opposite
 * shapes of text (this one refuses DRL and accepts only {@code /command} lines).
 */
final class WatchBlock {

    private final Duration deadline;
    private final List<String> lines = new ArrayList<>();

    WatchBlock(Duration deadline) {
        this.deadline = deadline;
    }

    Duration deadline() {
        return deadline;
    }

    void add(String line) {
        lines.add(line);
    }

    List<String> lines() {
        return List.copyOf(lines);
    }
}
