package dev.kierat.drlshell.memory;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.drools.mvel.ConstraintEvaluationException;
import org.kie.api.event.rule.AfterMatchFiredEvent;
import org.kie.api.event.rule.AgendaEventListener;
import org.kie.api.event.rule.DefaultAgendaEventListener;
import org.kie.api.runtime.KieSession;
import org.kie.api.runtime.rule.ConsequenceException;

/**
 * Fires a session's agenda and reports what happened (solution-design.adoc's component map:
 * "Pending activations for {@code /agenda}, and the per-rule firing breakdown for {@code
 * /fire}"). Built for {@code /fire} (US-21); {@code /agenda} (US-22) is its documented second
 * caller, not built ahead of it (P-4).
 *
 * <p>Per-rule counting is done with an {@link AgendaEventListener} registered on the session
 * for the duration of one {@link #fire} call only, and removed afterward (in a {@code finally})
 * — nothing here needs it listening between calls, and a stray listener from an earlier call
 * must not double-count a later one. {@code byRule} accumulates in the order {@code
 * afterMatchFired} events actually arrive — firing order, never insertion or definition order
 * (solution-design.adoc D-2's own warning that a rule-base update reorders activations
 * unrelated to insertion) — a rule that fires more than once keeps the position of its first
 * firing, with its count accumulated there, rather than being re-sorted.
 *
 * <h2>What was verified empirically before this class was written (P-3)</h2>
 *
 * <ul>
 * <li><b>The bound signal.</b> {@code KieSession.fireAllRules(int)}'s returned {@code int} is
 * the exact number of activations actually fired by that call — confirmed against this
 * project's own {@code kie-api} version (a spike: {@code fireAllRules(1)} against 3 eligible
 * returned {@code 1}; a following {@code fireAllRules(10)} against the 2 remaining returned
 * {@code 2}; a further {@code fireAllRules(10)} against 0 remaining returned {@code 0}). The
 * simplest signal survives: comparing the returned total against the requested bound is
 * sufficient to know whether the bound was the reason firing stopped — no second, speculative
 * probe is needed.
 * <li><b>The thrown-consequence wrapper.</b> An ordinary {@code RuntimeException} raised inside
 * a consequence surfaces from {@code fireAllRules} wrapped in {@link ConsequenceException},
 * whose {@link ConsequenceException#getRule()} names the firing rule directly (no message
 * parsing needed) and whose {@link ConsequenceException#getCause()} is the original exception —
 * {@code getCause().getMessage()} is what this class reports, not {@code
 * ConsequenceException.getMessage()} itself, which is Drools' own verbose "Exception executing
 * consequence for rule ..." wrapper text, not the user's exception message. Also verified:
 * {@code afterMatchFired} does <em>not</em> fire for the match whose consequence throws — only
 * for matches that already completed — so {@code byRule}/the returned firing count at the
 * moment of a {@link FireResult.Threw} already excludes it, with no separate adjustment needed;
 * and a fact modified by an earlier, successfully-fired activation keeps its mutated state
 * after the throw (spiked directly against a real session, not assumed).
 * </ul>
 */
public final class AgendaInspector {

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
     * a consequence's own exception, nor for a constraint's (M5: an unassigned global
     * dereferenced in a constraint throws {@code ConstraintEvaluationException}, a distinct,
     * unrelated type from {@code ConsequenceException} — found empirically while characterizing
     * `US-11`'s own Hazard 3, which the milestone plan's own measurement had described as silent
     * and was not) — both are reported as {@link FireResult.Threw}, not propagated, so a caller
     * never needs its own {@code try/catch} around this call.
     *
     * <p><b>US-36:</b> whatever a fired consequence writes to {@code System.out}/{@code
     * System.err} is captured for the duration of {@code fireAllRules}, never left to leak
     * straight to the real terminal outside this shell's own rendering — the identical
     * capture-and-return shape {@code RuleBase.withConsoleCaptured} already uses around a
     * *build* (C-5), a second window on the same technique, applied here around a *fire*. Both
     * {@link FireResult.Completed}/{@link FireResult.Threw} carry it, trimmed of a trailing
     * newline only — empty, never merely blank-padded, when nothing was written (P-8).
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
            // A constraint referencing an unassigned global (M5, US-11's own "Hazard 3") throws
            // here, not as a ConsequenceException — no getRule() exists on this type, and its own
            // message already names the rule and the failing constraint text, unlike
            // ConsequenceException's cause chain, which is Drools' own MVEL-internal parse-context
            // dump, not the user's exception — so the outer message is what is reported, not the
            // cause's.
            int firedBeforeFailure = counts.values().stream().mapToInt(Integer::intValue).sum();
            return new FireResult.Threw(firedBeforeFailure, byRule(counts), "unknown", e.getMessage(), e,
                    consequenceOutput(captured));
        } finally {
            System.setOut(originalOut);
            System.setErr(originalErr);
            session.removeEventListener(listener);
        }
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

    /** What one {@link #fire} call produced — mapped to an {@code Outcome} by {@code Shell}. */
    public sealed interface FireResult {

        /**
         * Firing ran to completion (bounded or not) without a consequence throwing.
         * {@code consequenceOutput} is US-36's own addition — whatever a fired consequence
         * wrote, captured rather than leaked to the real terminal; empty when nothing was
         * written.
         */
        record Completed(int total, List<RuleFiring> byRule, boolean limitReached, String consequenceOutput)
                implements FireResult {
        }

        /**
         * A consequence threw. {@code firedBeforeFailure}/{@code byRule} count only activations
         * that completed before the throw — the failing match itself is excluded, since {@code
         * afterMatchFired} never fires for it (verified, see class Javadoc).
         * {@code consequenceOutput} (US-36) is whatever was written before the throw.
         */
        record Threw(int firedBeforeFailure, List<RuleFiring> byRule, String ruleName, String message,
                Throwable cause, String consequenceOutput) implements FireResult {
        }
    }
}
