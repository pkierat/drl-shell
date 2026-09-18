package dev.kierat.drlshell.acceptance;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import org.jspecify.annotations.Nullable;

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
    private final List<Object> insertedFacts = new ArrayList<>();
    private final List<Outcome> outcomes = new ArrayList<>();
    private final Shell shell = new Shell();
    private @Nullable Outcome lastOutcome;
    private String lastConsoleOutput = "";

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
     * Submits one complete snippet - either a whole multi-line block in one call, or one line of an
     * already-buffered one - and records the resulting {@link Outcome}. Deliberately does not
     * swallow an exception: {@link Shell#execute} promising never to throw for user input is
     * exactly the kind of claim a scenario should be free to disprove.
     *
     * <p>{@code System.out}/{@code System.err} are captured for the duration of the call and
     * recorded ({@link #lastConsoleOutput}) - needed for the "any output produced by consequences
     * appears in the terminal" scenario, since a consequence's own {@code println} reaches the real
     * terminal directly ({@code TextRenderer} never captures it). This test fixture is the only
     * place that would otherwise let it leak into the surefire/failsafe log.
     */
    public void submit(String snippet) {
        PrintStream originalOut = System.out;
        PrintStream originalErr = System.err;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        try (PrintStream sink = new PrintStream(captured, true, StandardCharsets.UTF_8)) {
            System.setOut(sink);
            System.setErr(sink);
            lastOutcome = shell.execute(snippet).orElse(null);
            if (lastOutcome != null) {
                outcomes.add(lastOutcome);
            }
        } finally {
            System.setOut(originalOut);
            System.setErr(originalErr);
        }
        lastConsoleOutput = captured.toString(StandardCharsets.UTF_8);
    }

    /** Whatever a consequence itself printed during the most recent {@link #submit}. */
    public String lastConsoleOutput() {
        return lastConsoleOutput;
    }

    public Outcome lastOutcome() {
        if (lastOutcome == null) {
            throw new IllegalStateException(
                    "no Outcome yet: the last submission is still being buffered, or nothing "
                            + "has been submitted");
        }
        return lastOutcome;
    }

    /**
     * The most recent {@link Outcome} of a given type, searching backwards through everything
     * this scenario has submitted. Needed where one {@code Then} step has to
     * submit a further command of its own to read the shell's state - {@code /classpath}, to
     * check what the classpath now holds - which would otherwise overwrite the very outcome
     * the next {@code Then} is about. Deliberately narrow: it asserts against a real outcome
     * this scenario actually produced, never a remembered copy of one.
     */
    public <T extends Outcome> T lastOutcomeOfType(Class<T> type) {
        for (int i = outcomes.size() - 1; i >= 0; i--) {
            if (type.isInstance(outcomes.get(i))) {
                return type.cast(outcomes.get(i));
            }
        }
        throw new IllegalStateException("no " + type.getSimpleName() + " outcome in this scenario");
    }

    /**
     * Reaches into {@link Shell#session} to insert a fact directly - the narrow, test-only
     * substitute for {@code /insert}, which does not exist yet.
     * Kept centralized here, rather than each step class reaching into {@code Shell}
     * ad hoc, so there is exactly one seam to revisit once {@code /insert} lands for real.
     */
    public Object insertFact(Object fact) {
        shell.ruleBase().session().insert(fact);
        insertedFacts.add(fact);
        return fact;
    }

    /** The most recently inserted fact - every rule scenario inserts exactly one. */
    public Object lastInsertedFact() {
        if (insertedFacts.isEmpty()) {
            throw new IllegalStateException("no fact has been inserted yet");
        }
        return insertedFacts.get(insertedFacts.size() - 1);
    }

    /** The test-only substitute for {@code /fire}, which does not exist yet. */
    public void fireAllRules() {
        shell.ruleBase().session().fireAllRules();
    }

    /** How many facts working memory currently holds - used to prove that facts survive a redefinition. */
    public long factCount() {
        return shell.ruleBase().session().getFactCount();
    }
}
