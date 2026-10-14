package dev.kierat.drlshell.memory;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import org.drools.mvel.ConstraintEvaluationException;
import org.kie.api.event.rule.AfterMatchFiredEvent;
import org.kie.api.event.rule.AgendaEventListener;
import org.kie.api.event.rule.DefaultAgendaEventListener;
import org.kie.api.runtime.KieSession;
import org.kie.api.runtime.rule.ConsequenceException;

import dev.kierat.drlshell.engine.RuleBase;

/**
 * Fires a session's agenda and reports what happened: pending activations for {@code /agenda},
 * and the per-rule firing breakdown for {@code /fire}.
 *
 * <p>Per-rule counting is done with an {@link AgendaEventListener} registered on the session
 * for the duration of one {@link #fire} call only, and removed afterward (in a {@code finally})
 * - nothing here needs it listening between calls, and a stray listener from an earlier call
 * must not double-count a later one. {@code byRule} accumulates in the order {@code
 * afterMatchFired} events actually arrive - firing order, never insertion or definition order;
 * a rule-base update reorders activations unrelated to insertion order - a rule that fires more
 * than once keeps the position of its first firing, with its count accumulated there, rather
 * than being re-sorted.
 *
 * <h2>Engine behavior this class relies on</h2>
 *
 * <ul>
 * <li><b>The bound signal.</b> {@code KieSession.fireAllRules(int)}'s returned {@code int} is
 * the exact number of activations actually fired by that call. Comparing the returned total
 * against the requested bound is sufficient to know whether the bound was the reason firing
 * stopped - no second, speculative probe is needed.
 * <li><b>The thrown-consequence wrapper.</b> An ordinary {@code RuntimeException} raised inside
 * a consequence surfaces from {@code fireAllRules} wrapped in {@link ConsequenceException},
 * whose {@link ConsequenceException#getRule()} names the firing rule directly (no message
 * parsing needed) and whose {@link ConsequenceException#getCause()} is the original exception -
 * {@code getCause().getMessage()} is what this class reports, not {@code
 * ConsequenceException.getMessage()} itself, which is Drools' own verbose "Exception executing
 * consequence for rule ..." wrapper text, not the user's exception message. {@code
 * afterMatchFired} does <em>not</em> fire for the match whose consequence throws - only for
 * matches that already completed - so {@code byRule}/the returned firing count at the moment of
 * a {@link FireResult.Threw} already excludes it, with no separate adjustment needed; a fact
 * modified by an earlier, successfully-fired activation keeps its mutated state after the throw.
 * </ul>
 */
public final class AgendaInspector {

    /** {@code shell.Rule_adult0Eval0Invoker@b973f055 : } - this shell's own generated class, never the author's. */
    private static final Pattern GENERATED_INVOKER_PREFIX =
            Pattern.compile("^\\S+Invoker@[0-9a-fA-F]+\\s*:\\s*");

    private AgendaInspector() {
    }

    public record Bound(int value) {
        public static final Bound UNBOUNDED = new Bound(-1);
        public static Bound of(int bound) { return new Bound(bound); }
        boolean isBounded() { return value > -1; }
    }

    /**
     * Fires {@code session}'s agenda once: unbounded when {@code max} is empty ({@code /fire}),
     * bounded to at most {@code max} activations otherwise ({@code /fire <n>}). Never throws for
     * a consequence's own exception, nor for a constraint's - an unassigned global dereferenced
     * in a constraint throws {@code ConstraintEvaluationException}, a distinct, unrelated type
     * from {@code ConsequenceException} - both are reported as {@link FireResult.Threw}, not
     * propagated, so a caller never needs its own {@code try/catch} around this call.
     *
     * <p>Whatever a fired consequence writes to {@code System.out}/{@code System.err} is
     * captured for the duration of {@code fireAllRules}, never left to leak straight to the real
     * terminal outside this shell's own rendering - the identical capture-and-return technique
     * {@code RuleBase.withConsoleCaptured} uses around a build, applied here around a fire. Both
     * {@link FireResult.Completed}/{@link FireResult.Threw} carry it, trimmed of a trailing
     * newline only - empty, never merely blank-padded, when nothing was written.
     */
    public static FireResult fire(KieSession session, Bound max) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        AgendaEventListener listener = new DefaultAgendaEventListener() {
            @Override
            public void afterMatchFired(AfterMatchFiredEvent event) {
                counts.merge(event.getMatch().getRule().getName(), 1, Integer::sum);
            }
        };
        session.addEventListener(listener);
        PrintStream originalOut = System.out;
        PrintStream originalErr = System.err;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        try (PrintStream sink = new PrintStream(captured, true, StandardCharsets.UTF_8)) {
            System.setOut(sink);
            System.setErr(sink);
            int total = max.isBounded() ? session.fireAllRules(max.value()) : session.fireAllRules();
            boolean limitReached = max.isBounded() && total == max.value();
            return new FireResult.Completed(total, byRule(counts), limitReached, consequenceOutput(captured));
        } catch (ConsequenceException e) {
            int firedBeforeFailure = counts.values().stream().mapToInt(Integer::intValue).sum();
            String ruleName = e.getRule() != null ? e.getRule().getName() : "unknown";
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            return new FireResult.Threw(firedBeforeFailure, byRule(counts), ruleName, cause.getMessage(), cause,
                    consequenceOutput(captured));
        } catch (ConstraintEvaluationException e) {
            // A constraint referencing an unassigned global throws this rather than a
            // consequence exception. This type has no rule accessor, and its own message already
            // names the rule and the failing constraint text - unlike a consequence exception's
            // cause chain, which is an MVEL-internal parse-context dump rather than the author's
            // exception - so the outer message is what is reported.
            int firedBeforeFailure = counts.values().stream().mapToInt(Integer::intValue).sum();
            return new FireResult.Threw(firedBeforeFailure, byRule(counts), "unknown", e.getMessage(), e,
                    consequenceOutput(captured));
        } catch (RuntimeException | StackOverflowError | UnsupportedClassVersionError e) {
            // The two catches above name the two shapes this project had measured, and they
            // are not the only ones. An eval() in a rule's left-hand side that throws surfaces
            // as a plain RuntimeException naming the generated invoker class, and a function
            // that recurses without a base case surfaces as a StackOverflowError, which is not
            // an Exception at all and used to walk past every backstop this shell has, ending
            // the process. So did a consequence that first loads a class compiled for a newer
            // Java: compiling the rule reads the class's bytes without defining it, and the JVM
            // refuses it only when the consequence runs. Both are the author's own rule code failing while the engine runs it,
            // which is exactly what a thrown result reports. Catching here is also what keeps
            // the per-rule counts and the captured output of everything that DID fire in this
            // same call, all of which used to be discarded with the exception.
            int firedBeforeFailure = counts.values().stream().mapToInt(Integer::intValue).sum();
            return new FireResult.Threw(firedBeforeFailure, byRule(counts), "unknown", firingFailureMessage(e), e,
                    consequenceOutput(captured));
        } finally {
            System.setOut(originalOut);
            System.setErr(originalErr);
            session.removeEventListener(listener);
        }
    }

    /**
     * What a fire-time throw with no shape of its own is reported as.
     *
     * <p>A stack overflow carries no message at all, so it gets its own wording. An
     * {@code eval()} that throws carries one, but it opens with the generated invoker class this
     * shell's own build produced - text the author never typed and cannot act on. The real
     * exception rides on the cause, whose message is the author's own, so the generated prefix
     * is stripped only when there is no cause to prefer over it.
     */
    private static String firingFailureMessage(Throwable thrown) {
        if (thrown instanceof StackOverflowError) {
            return "evaluating this rule overflowed the stack - check for a function or a rule "
                    + "that calls itself without a base case";
        }
        if (thrown instanceof UnsupportedClassVersionError tooNew) {
            return RuleBase.linkageFailureMessage(tooNew);
        }
        Throwable cause = thrown.getCause();
        if (cause != null && cause.getMessage() != null && !cause.getMessage().isBlank()) {
            return cause.getMessage();
        }
        String message = thrown.getMessage();
        if (message == null) {
            return thrown.getClass().getSimpleName();
        }
        return GENERATED_INVOKER_PREFIX.matcher(message).replaceFirst("");
    }

    private static String consequenceOutput(ByteArrayOutputStream captured) {
        return captured.toString(StandardCharsets.UTF_8).stripTrailing();
    }

    private static List<RuleFiring> byRule(Map<String, Integer> counts) {
        List<RuleFiring> firings = new ArrayList<>(counts.size());
        counts.forEach((name, count) -> firings.add(new RuleFiring(name, count)));
        return firings;
    }

    /** One rule's contribution to a {@link FireResult}: its name and how many times it fired. */
    public record RuleFiring(String ruleName, int count) {
    }

    /** What one {@link #fire} call produced - mapped to an {@code Outcome} by {@code Shell}. */
    public sealed interface FireResult {

        /**
         * Firing ran to completion (bounded or not) without a consequence throwing.
         * {@code consequenceOutput} is whatever a fired consequence wrote, captured rather than
         * leaked to the real terminal; empty when nothing was written.
         */
        record Completed(int total, List<RuleFiring> byRule, boolean limitReached, String consequenceOutput)
                implements FireResult {
        }

        /**
         * A consequence threw. {@code firedBeforeFailure}/{@code byRule} count only activations
         * that completed before the throw - the failing match itself is excluded, since {@code
         * afterMatchFired} never fires for it (see class Javadoc).
         * {@code consequenceOutput} is whatever was written before the throw.
         */
        record Threw(int firedBeforeFailure, List<RuleFiring> byRule, String ruleName, String message,
                Throwable cause, String consequenceOutput) implements FireResult {
        }
    }
}
