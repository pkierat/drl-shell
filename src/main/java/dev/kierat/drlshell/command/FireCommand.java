package dev.kierat.drlshell.command;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

import org.jspecify.annotations.Nullable;
import org.kie.api.runtime.KieSession;
import org.kie.api.runtime.rule.AgendaGroup;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.Shell;
import dev.kierat.drlshell.engine.RuleBase;
import dev.kierat.drlshell.engine.RuleBaseInspector;
import dev.kierat.drlshell.memory.AgendaInspector;
import dev.kierat.drlshell.memory.AgendaInspector.FireResult;
import dev.kierat.drlshell.memory.AgendaInspector.RuleFiring;

/**
 * {@code /fire [n] | --agenda-group <g>}: runs the agenda through {@link AgendaInspector},
 * mapped to {@link Outcome.RulesFired}/{@link Outcome.FireFailed} for the plain form, {@link
 * Outcome.AgendaGroupFired}/{@link Outcome.AgendaGroupFireFailed} for the grouped one. By the
 * time this command can be reached, every resource installation has already flushed Phreak's
 * own lazy propagation ({@code RuleBase.flushPropagation}) - this command never has to reason
 * about {@code C-10} or {@code C-23} itself.
 *
 * <p><b>The two are mutually exclusive, not composable (post-M9 review T9).</b> {@code
 * execute}'s own dispatch checks whether the whole argument starts with {@code --agenda-group}
 * before ever trying to parse a bound, so {@code /fire 1 --agenda-group g} and
 * {@code /fire --agenda-group g 1} both fail - the first as an invalid bound, the second as an
 * unknown group named {@code "g 1"} - regardless of what square brackets elsewhere might
 * suggest. This class's own syntax line states that plainly rather than advertising a
 * combination nothing here supports; building the combination would be new behaviour needing
 * its own {@code docs/user-stories.adoc} amendment (`US-22`'s own four scenarios never mention
 * a bound), not a fix to this class.
 *

 * <p>Never touches {@code FactHandleRegistry} or calls {@code session.insert} itself - any
 * mutation this command causes is only whatever the fired consequences themselves do, which is
 * the entire point of the command, not a side effect to guard against.
 *
 * <p>{@code --agenda-group <g>} sets focus only after confirming some rule actually declares
 * {@code g} ({@code RuleBaseInspector}, already built for {@code /rules}) - an unknown group
 * fires nothing and never touches focus at all: a warning states that the group has no rules,
 * and nothing fires.
 *
 * <p><b>{@code --agenda-group} fires only that group (post-M8 review S2).</b> {@code setFocus()}
 * followed by an unbounded {@code fireAllRules()} drains the focused group and then falls
 * straight through to whatever the focus stack holds underneath - {@code MAIN} included, since
 * {@code kie-api}'s {@code AgendaGroup} exposes no way to ask "is this group still active" (only
 * {@code getName()}/{@code clear()}/{@code setFocus()}). {@link #fireGroupOnly} fires one
 * activation at a time instead, gated each iteration on whether {@link RuleBase
 * #pendingActivations()} - {@code /agenda}'s own primitive - still holds a match belonging to
 * the group, stopping the instant it does not; whatever the focus stack holds underneath is left
 * genuinely untouched. An {@code AgendaFilter} rejecting every non-group match was considered
 * and rejected for the identical reason {@code /agenda} itself already declined one:
 * {@code IncrementalRuleBaseTest}'s own pinned {@code RejectingAgendaFilterIsDestructive}
 * finding - a filtered-out match is discarded outright, not deferred for a later, unfiltered
 * fire, which this method's own loop still needs to reach it.
 */
final class FireCommand implements ShellCommand {

    private static final String AGENDA_GROUP_FLAG = "--agenda-group";

    // A Supplier, never the KieSession itself. A session captured at construction goes on being
    // addressed after the live one is replaced - silently, because a discarded session that
    // has not been disposed still accepts every call.
    private final Supplier<KieSession> sessionSupplier;
    // A Supplier, never the RuleBase itself - a rule base captured at construction would be the
    // one /reset had thrown away. Needed only for fireGroupOnly's own pendingActivations() read.
    private final Supplier<RuleBase> ruleBaseSupplier;
    private final RuleBaseInspector ruleBaseInspector;

    FireCommand(Shell shell) {
        this.sessionSupplier = shell::session;
        this.ruleBaseSupplier = shell::ruleBase;
        this.ruleBaseInspector = shell.ruleBaseInspector();
    }

    @Override
    public String name() {
        return "fire";
    }

    @Override
    public String syntax() {
        return "/fire [n] | --agenda-group <g>";
    }

    @Override
    public String help() {
        return "Fire eligible rule activations: all of them, at most n, or only one agenda group.";
    }

    @Override
    public String topic() {
        return "Working Memory";
    }

    @Override
    public String example() {
        return "/fire";
    }

    @Override
    public Outcome execute(String arguments) {
        String trimmed = arguments.strip();
        if (trimmed.equals(AGENDA_GROUP_FLAG) || trimmed.startsWith(AGENDA_GROUP_FLAG + " ")) {
            return fireAgendaGroup(unquote(trimmed.substring(AGENDA_GROUP_FLAG.length()).strip()));
        }

        AgendaInspector.Bound bound = AgendaInspector.Bound.UNBOUNDED;
        if (!trimmed.isEmpty()) {
            Optional<Integer> parsed = parseBound(trimmed);
            if (parsed.isEmpty()) {
                // A located NoOp naming the problem, not a silent fallback to unbounded.
                return new Outcome.NoOp("'" + trimmed + "' is not a valid activation bound - expected a non-negative integer");
            }
            bound = AgendaInspector.Bound.of(parsed.get());
        }

        FireResult result = AgendaInspector.fire(session(), bound);
        return switch (result) {
            case FireResult.Completed(int total, List<RuleFiring> byRule, boolean limitReached, String consequenceOutput) ->
                    new Outcome.RulesFired(total, toOutcomeFirings(byRule), limitReached, consequenceOutput);
            case FireResult.Threw(int firedBeforeFailure, List<RuleFiring> byRule, String ruleName, String message,
                    Throwable cause, String consequenceOutput) ->
                    new Outcome.FireFailed(firedBeforeFailure, toOutcomeFirings(byRule), ruleName, message, cause,
                            consequenceOutput);
        };
    }

    private Outcome fireAgendaGroup(String group) {
        if (group.isEmpty()) {
            return new Outcome.NoOp(AGENDA_GROUP_FLAG + " requires a group name");
        }
        boolean groupDeclared = ruleBaseInspector.rules().stream()
                .anyMatch(rule -> group.equals(rule.agendaGroup()));
        // post-M9 review T8: RuleBaseInspector.rules() answers what the KieBase declares;
        // session().getAgenda().getAgendaGroup(group) answers what the live session's own
        // agenda actually created - two different authorities that agree in the ordinary case
        // and can be driven apart (T1's own reproduction did, before that scan was fixed), so
        // this is checked directly rather than trusted to follow from groupDeclared alone.
        AgendaGroup agendaGroup = groupDeclared ? session().getAgenda().getAgendaGroup(group) : null;
        if (!groupDeclared || agendaGroup == null) {
            return new Outcome.NoOp("no rule declares agenda group \"" + group + "\" - nothing fires");
        }

        agendaGroup.setFocus();
        FireResult result = fireGroupOnly(group);
        return switch (result) {
            case FireResult.Completed(int total, List<RuleFiring> byRule, boolean limitReached, String consequenceOutput) ->
                    new Outcome.AgendaGroupFired(group, total, toOutcomeFirings(byRule), limitReached, consequenceOutput);
            case FireResult.Threw(int firedBeforeFailure, List<RuleFiring> byRule, String ruleName, String message,
                    Throwable cause, String consequenceOutput) ->
                    new Outcome.AgendaGroupFireFailed(group, firedBeforeFailure, toOutcomeFirings(byRule), ruleName,
                            message, cause, consequenceOutput);
        };
    }

    /**
     * See the class Javadoc's own "{@code --agenda-group} fires only that group" section for
     * why this exists instead of a single unbounded {@code fireAllRules()}. {@code
     * limitReached} is always reported {@code false}: this loop is never bounded by a count,
     * only by the group itself emptying, so there is never a suppressed remainder to disclose.
     */
    private FireResult fireGroupOnly(String group) {
        int totalFired = 0;
        List<RuleFiring> byRule = new ArrayList<>();
        StringBuilder consequenceOutput = new StringBuilder();

        while (anyPendingActivationInGroup(group)) {
            FireResult step = AgendaInspector.fire(session(), AgendaInspector.Bound.of(1));
            switch (step) {
                case FireResult.Completed(int total, List<RuleFiring> stepByRule, var ignored, String output) -> {
                    if (total == 0) {
                        // Safety net against an infinite loop, not a reachable path in
                        // practice: the check above already found a pending match in the
                        // group, and the group is on top of the focus stack (just set), so
                        // the next single fire must draw from it.
                        return new FireResult.Completed(totalFired, byRule, false, finish(consequenceOutput));
                    }
                    totalFired += total;
                    mergeInto(byRule, stepByRule);
                    appendOutput(consequenceOutput, output);
                }
                case FireResult.Threw(int firedBeforeFailure, List<RuleFiring> stepByRule, String ruleName,
                        String message, Throwable cause, String output) -> {
                    totalFired += firedBeforeFailure;
                    mergeInto(byRule, stepByRule);
                    appendOutput(consequenceOutput, output);
                    return new FireResult.Threw(totalFired, byRule, ruleName, message, cause, finish(consequenceOutput));
                }
            }
        }
        return new FireResult.Completed(totalFired, byRule, false, finish(consequenceOutput));
    }

    /**
     * Whether {@link RuleBase#pendingActivations()} - {@code /agenda}'s own primitive - still
     * holds a match for a rule declaring {@code group}. {@code fireAllRules(0)} forces Phreak's
     * own lazy propagation first, the same precaution {@code /agenda} already takes: a match
     * against an already-existing rule, not only a newly-installed one, is otherwise invisible
     * to the listener until something forces network evaluation (C-10's own broader shape).
     */
    private boolean anyPendingActivationInGroup(String group) {
        ruleBase().session().fireAllRules(0);
        return ruleBase().pendingActivations().stream()
                .anyMatch(match -> group.equals(groupOf(match.getRule().getName())));
    }

    private @Nullable String groupOf(String ruleName) {
        return ruleBaseInspector.rule(ruleName).map(RuleBaseInspector.RuleAttributes::agendaGroup).orElse(null);
    }

    /** Merges one fire step's own firings into the running total, by rule name - the same "keep the first firing's position, accumulate the count" rule {@link AgendaInspector#fire} itself follows. */
    private static void mergeInto(List<RuleFiring> accumulated, List<RuleFiring> step) {
        for (RuleFiring firing : step) {
            int index = indexOfRule(accumulated, firing.ruleName());
            if (index >= 0) {
                RuleFiring existing = accumulated.get(index);
                accumulated.set(index, new RuleFiring(existing.ruleName(), existing.count() + firing.count()));
            } else {
                accumulated.add(firing);
            }
        }
    }

    private static int indexOfRule(List<RuleFiring> firings, String ruleName) {
        for (int i = 0; i < firings.size(); i++) {
            if (firings.get(i).ruleName().equals(ruleName)) {
                return i;
            }
        }
        return -1;
    }

    private static void appendOutput(StringBuilder accumulated, String piece) {
        if (piece.isBlank()) {
            return;
        }
        if (!accumulated.isEmpty()) {
            accumulated.append('\n');
        }
        accumulated.append(piece);
    }

    private static String finish(StringBuilder consequenceOutput) {
        return consequenceOutput.toString().stripTrailing();
    }

    private static String unquote(String text) {
        return text.length() >= 2 && text.startsWith("\"") && text.endsWith("\"")
                ? text.substring(1, text.length() - 1)
                : text;
    }

    private static Optional<Integer> parseBound(String text) {
        try {
            int value = Integer.parseInt(text);
            return value < 0 ? Optional.empty() : Optional.of(value);
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    private static List<Outcome.RuleFiring> toOutcomeFirings(List<RuleFiring> firings) {
        return firings.stream().map(f -> new Outcome.RuleFiring(f.ruleName(), f.count())).toList();
    }

    /** The live session, resolved afresh at every use. */
    private KieSession session() {
        return sessionSupplier.get();
    }

    /** The live rule base, resolved afresh at every use. */
    private RuleBase ruleBase() {
        return ruleBaseSupplier.get();
    }
}
