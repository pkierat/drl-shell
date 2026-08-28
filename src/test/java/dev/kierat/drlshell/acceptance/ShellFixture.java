package dev.kierat.drlshell.acceptance;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.Shell;

/**
 * State shared between step classes within one scenario.
 *
 * <p>Instantiated per scenario by cucumber-picocontainer, so step classes can declare it
 * as a constructor parameter and see the same instance.
 */
public class ShellFixture {

    private final List<String> output = new ArrayList<>();
    private final Shell shell = new Shell();
    private Optional<Outcome> lastOutcome = Optional.empty();

    public void record(String line) {
        output.add(line);
    }

    public List<String> output() {
        return List.copyOf(output);
    }

    public Shell shell() {
        return shell;
    }

    /**
     * Submits one complete snippet — either a whole multi-line block in one call, or one line
     * of an already-buffered one — and records the resulting {@link Outcome}. Deliberately
     * does not swallow an exception: {@link Shell#execute} promising never to throw for user
     * input (task T8) is exactly the kind of claim a scenario should be free to disprove.
     */
    public void submit(String snippet) {
        lastOutcome = shell.execute(snippet);
    }

    public Outcome lastOutcome() {
        return lastOutcome.orElseThrow(() -> new IllegalStateException(
                "no Outcome yet: the last submission is still being buffered, or nothing "
                        + "has been submitted"));
    }
}
