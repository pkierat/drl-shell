package dev.kierat.drlshell.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.kie.api.definition.type.FactType;
import org.kie.api.runtime.KieSession;

import dev.kierat.drlshell.Shell;

/**
 * Proves "eligible to fire," "evaluated against facts already in working memory," and "rule
 * attributes are respected" scenarios directly against the engine - the same way the
 * fact-construction criteria were proved independent of {@code /insert}. There is no {@code
 * /insert} or {@code /fire} yet, so every test here submits through
 * {@link Shell#execute} and reaches into {@link Shell#session} only for the parts those future
 * commands would otherwise do.
 *
 * <p>A consequence's side effect is observed through {@link #fired}, a plain static list, rather
 * than a DRL {@code global} - {@code Shell} does not wire globals into a rule's preamble yet, so a
 * consequence instead calls this class back through its own fully qualified name, which needs no
 * {@code import} either (that policy is left to later stories; a fully qualified reference
 * sidesteps it entirely).
 *
 * <p><b>Both this class and {@link #fired} must be {@code public}</b> - found empirically: a
 * package-private class is rejected by the rule's own consequence compiler with "the type ... is
 * not visible", even though the reference is fully qualified and the class is loaded through the
 * same classloader hierarchy.
 *
 * <p><b>The double match:</b> every test that inserts a fact <em>before</em> the first rule able to
 * match it is submitted calls {@code fireAllRules()} once, as a no-op, before that submission - the
 * workaround this project's own spike found for a real double-firing defect (pinned precisely in
 * {@code IncrementalRuleBaseTest}). Skipping that no-op fire here would make these tests about the
 * double match, not about the attribute each is named for.
 *
 * <p><b>The agenda-group crash:</b> {@code agenda-group} (and its replacement,
 * {@code ruleflow-group}) crash the raw engine outright when a matching fact fires for a rule
 * carrying one, added to a {@code KieBase} that already has a live session attached - not because
 * of the attribute itself or because the rule was "added after the session exists" (both wrong,
 * corrected in the design document), but because a session live at update time is what the crash
 * actually needs. {@code lock-on-active} is therefore proved here against the default {@code MAIN}
 * group, which every session already has focus on and never needs {@code getAgendaGroup} called
 * for. The {@code agenda-group} test below is the one test in this class that deliberately does
 * <em>not</em> go through {@link Shell} any more - {@code RuleBase.checkAgendaGroupAttribute} now
 * refuses the attribute at submission, so only a raw {@link SessionFixture} still reaches the
 * engine's own crash this class exists to pin.
 */
public class RuleAttributeContractTest {

    public static final List<String> fired = Collections.synchronizedList(new ArrayList<>());

    @BeforeEach
    void clearFired() {
        fired.clear();
    }

    private static final String DECLARE_PERSON = """
            declare Person
                name : String
                age  : int
            end
            """;

    private static Object person(FactType type, String name, int age) throws Exception {
        Object fact = type.newInstance();
        type.set(fact, "name", name);
        type.set(fact, "age", age);
        return fact;
    }

    @Test
    @DisplayName("a rule is evaluated against a fact already in working memory, and its "
            + "consequence's side effect is observable when fired")
    void ruleFiresAgainstAFactAlreadyInWorkingMemory() throws Exception {
        try (Shell shell = new Shell()) {
            shell.execute(DECLARE_PERSON);
            shell.ruleBase().session().insert(person(shell.ruleBase().factType("Person").orElse(null), "Ann", 30));
            shell.ruleBase().session().fireAllRules(); // a no-op here: no rule matches yet

            shell.execute("""
                    rule "adult"
                    when
                        $p : Person(age >= 18)
                    then
                        dev.kierat.drlshell.engine.RuleAttributeContractTest.fired
                                .add("adult:" + $p.getName());
                    end
                    """);

            shell.ruleBase().session().fireAllRules();

            assertThat(fired).containsExactly("adult:Ann");
        }
    }

    @Nested
    @DisplayName("salience")
    class Salience {

        @Test
        @DisplayName("two eligible rules fire in salience order, "
                + "highest first, from a single fireAllRules() call")
        void higherSalienceFiresFirst() throws Exception {
            try (Shell shell = new Shell()) {
                shell.execute(DECLARE_PERSON);
                shell.execute("""
                        rule "high"
                            salience 10
                        when
                            $p : Person(age >= 18)
                        then
                            dev.kierat.drlshell.engine.RuleAttributeContractTest.fired
                                    .add("high");
                        end
                        """);
                shell.execute("""
                        rule "low"
                            salience 5
                        when
                            $p : Person(age >= 18)
                        then
                            dev.kierat.drlshell.engine.RuleAttributeContractTest.fired
                                    .add("low");
                        end
                        """);
                shell.ruleBase().session().insert(person(shell.ruleBase().factType("Person").orElse(null), "Ann", 30));

                shell.ruleBase().session().fireAllRules();

                assertThat(fired).containsExactly("high", "low");
            }
        }
    }

    @Nested
    @DisplayName("no-loop")
    class NoLoop {

        private static final String DECLARE_COUNTER = """
                declare Counter
                    count : int
                end
                """;

        @Test
        @DisplayName("a no-loop rule's own consequence does not re-trigger it, even though "
                + "its LHS still matches after the modify")
        void noLoopFiresExactlyOnce() throws Exception {
            try (Shell shell = new Shell()) {
                shell.execute(DECLARE_COUNTER);
                shell.execute("""
                        rule "increment"
                            no-loop
                        when
                            $c : Counter(count < 100)
                        then
                            modify($c) { setCount($c.getCount() + 1) }
                        end
                        """);

                FactType counterType = shell.ruleBase().factType("Counter").orElse(null);
                Object counter = counterType.newInstance();
                counterType.set(counter, "count", 0);
                shell.ruleBase().session().insert(counter);

                shell.ruleBase().session().fireAllRules();

                assertThat(counterType.get(counter, "count"))
                        .as("no-loop: exactly one activation, not a cascade to the LHS's own "
                                + "boundary")
                        .isEqualTo(1);
            }
        }

        @Test
        @DisplayName("contrast: without no-loop, the same rule cascades until its own LHS "
                + "stops matching - proving the attribute, not mere coincidence, is what "
                + "bounds the previous test at one activation")
        void withoutNoLoopTheSameRuleCascades() throws Exception {
            try (Shell shell = new Shell()) {
                shell.execute(DECLARE_COUNTER);
                shell.execute("""
                        rule "increment"
                        when
                            $c : Counter(count < 100)
                        then
                            modify($c) { setCount($c.getCount() + 1) }
                        end
                        """);

                FactType counterType = shell.ruleBase().factType("Counter").orElse(null);
                Object counter = counterType.newInstance();
                counterType.set(counter, "count", 0);
                shell.ruleBase().session().insert(counter);

                shell.ruleBase().session().fireAllRules();

                assertThat(counterType.get(counter, "count"))
                        .as("bounded by the LHS's own guard, count < 100 - never an actual "
                                + "infinite loop, but the exact cascade no-loop exists to stop")
                        .isEqualTo(100);
            }
        }
    }

    @Nested
    @DisplayName("agenda-group: the raw engine's own crash")
    class AgendaGroup {

        /**
         * Drives {@link SessionFixture} directly, deliberately never {@link Shell} -
         * {@code RuleBase.checkAgendaGroupAttribute} now refuses this exact rule at
         * submission, before the engine ever sees it, so a {@code Shell}-routed version of
         * this test would prove nothing about the engine any more; it would only prove the
         * pre-check works, which {@code RuleBaseTest.AgendaGroupAttribute} already does. This
         * test's own job is unchanged since it was written: pin what the <em>raw</em> engine
         * does, independent of anything this project's code decides to do about it.
         */
        @Test
        @DisplayName("fireAllRules() itself crashes - not merely leaves the rule inert "
                + "- the moment a fact matches a rule whose non-default agenda group was "
                + "added after the live session already existed")
        void firingAFactThatMatchesACrossResourceAgendaGroupCrashes() throws Exception {
            try (SessionFixture fixture = new SessionFixture()) {
                fixture.write("declare-person", "package shell;\n" + DECLARE_PERSON);
                assertThat(fixture.buildAll()).isEmpty();
                KieSession session = fixture.newSession();

                fixture.write("restricted", """
                        package shell;
                        rule "restricted"
                            agenda-group "restricted-group"
                        when
                            $p : Person(age >= 18)
                        then
                        end
                        """);
                SessionFixture.capturingConsole(() -> {
                    fixture.incrementalBuild("restricted");
                    fixture.promote();
                });

                FactType personType = fixture.factType("Person");
                session.insert(person(personType, "Ann", 30));

                assertThatThrownBy(session::fireAllRules)
                        .as("the agenda group was never registered for a session created "
                                + "before the rule declaring it existed - deep inside "
                                + "phreak's own activation bookkeeping, not this project's code")
                        .isInstanceOf(NullPointerException.class);
            }
        }
    }

    @Nested
    @DisplayName("lock-on-active")
    class LockOnActive {

        private static final String DECLARE_COUNTER = """
                declare Counter
                    count : int
                end
                """;

        /**
         * No {@code agenda-group}: proved against the default {@code MAIN} group instead - a named
         * group cannot be used at all. {@code MAIN} always has focus, so nothing here ever calls
         * {@code getAgendaGroup}.
         *
         * <p>{@code count >= 0} rather than an unconstrained {@code Counter()} - found empirically
         * to matter: an unconstrained pattern's property reactivity toward a field no constraint of
         * its own names was inconsistent from run to run, whereas a pattern that explicitly
         * references the field {@code modifier} changes reactivates reliably every time. Needed for
         * the contrast test below to be deterministic, not for {@code lock-on-active} itself.
         */
        private static String watcherRule(boolean lockOnActive) {
            return """
                    rule "watcher"
                        %s
                        salience 10
                    when
                        $c : Counter(count >= 0)
                    then
                        dev.kierat.drlshell.engine.RuleAttributeContractTest.fired
                                .add("watcher");
                    end
                    """.formatted(lockOnActive ? "lock-on-active" : "");
        }

        private static final String MODIFIER_RULE = """
                rule "modifier"
                    salience 5
                when
                    $c : Counter(count == 0)
                then
                    modify($c) { setCount(1) }
                end
                """;

        @Test
        @DisplayName("a lock-on-active rule does not reactivate merely because another rule "
                + "changed a fact it also matches, while its group (MAIN) stays active")
        void lockOnActivePreventsReactivationWithinTheActiveGroup() throws Exception {
            try (Shell shell = new Shell()) {
                shell.execute(DECLARE_COUNTER);
                shell.execute(watcherRule(true));
                shell.execute(MODIFIER_RULE);

                FactType counterType = shell.ruleBase().factType("Counter").orElse(null);
                Object counter = counterType.newInstance();
                counterType.set(counter, "count", 0);
                shell.ruleBase().session().insert(counter);

                shell.ruleBase().session().fireAllRules();

                assertThat(fired)
                        .as("'watcher' fires once for the original match; lock-on-active "
                                + "blocks the reactivation 'modifier' would otherwise cause "
                                + "while MAIN stays active")
                        .containsExactly("watcher");
            }
        }

        @Test
        @DisplayName("contrast: without lock-on-active, the same watcher reactivates when "
                + "'modifier' changes the fact it matches, proving the attribute is what "
                + "the previous test depends on")
        void withoutLockOnActiveTheWatcherReactivates() throws Exception {
            try (Shell shell = new Shell()) {
                shell.execute(DECLARE_COUNTER);
                shell.execute(watcherRule(false));
                shell.execute(MODIFIER_RULE);

                FactType counterType = shell.ruleBase().factType("Counter").orElse(null);
                Object counter = counterType.newInstance();
                counterType.set(counter, "count", 0);
                shell.ruleBase().session().insert(counter);

                shell.ruleBase().session().fireAllRules();

                assertThat(fired).containsExactly("watcher", "watcher");
            }
        }
    }
}
