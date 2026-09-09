package dev.kierat.drlshell;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Optional;

import org.junit.jupiter.api.Test;

/**
 * {@code US-56}'s {@code T-5}: {@code /drop} composes its own reason to ask (live facts a
 * {@code DECLARE} removal would retract) with the standing policy, rather than being replaced by
 * it - "one question, not two" - and a rule/query/function/import drop, which has no facts of
 * its own, is still asked about under {@code --ask=local}/{@code --ask=all}, never under the
 * default policy ({@code M17} survival: byte-identical to {@code 1.1.0} for a local session).
 */
class DropConfirmationPolicyTest {

    @Test
    void aRuleDropIsNotAskedAboutUnderTheDefaultPolicy() {
        try (Shell shell = new Shell()) {
            shell.execute("declare Person\n    age : int\nend");
            shell.execute("rule \"adult\"\nwhen\n    Person(age >= 18)\nthen\nend");

            Outcome result = shell.execute("/drop 2").orElseThrow();

            assertThat(result).isInstanceOf(Outcome.Dropped.class);
        }
    }

    @Test
    void aRuleDropIsAskedAboutUnderAskEqualsAll() {
        try (Shell shell = new Shell()) {
            shell.changeSetting("ask", "all");
            shell.execute("declare Person\n    age : int\nend");
            shell.execute("rule \"adult\"\nwhen\n    Person(age >= 18)\nthen\nend");

            Outcome result = shell.execute("/drop 2").orElseThrow();

            assertThat(result).isInstanceOf(Outcome.ConfirmationRequired.class);

            Outcome confirmed = shell.execute("yes").orElseThrow();
            assertThat(confirmed).isInstanceOf(Outcome.Dropped.class);
        }
    }

    @Test
    void oneQuestionNotTwoWhenDroppingATypeWithLiveFactsUnderAskEqualsAll() {
        try (Shell shell = new Shell()) {
            shell.changeSetting("ask", "all");
            shell.execute("declare Person\n    name : String\n    age : int\nend");
            // --force on the setup insert: US-57 made /insert answer to the same standing
            // policy, and what this test is about is the question the command under test asks.
            shell.execute("/insert --force Person(name = \"Ann\", age = 30)");

            // Own reason (live facts) and the policy would each ask on their own - exactly one
            // question is actually asked, and it names both what is dropped and what is
            // retracted.
            Optional<Outcome> result = shell.execute("/drop 1");

            assertThat(result.orElseThrow()).isInstanceOfSatisfying(Outcome.ConfirmationRequired.class,
                    confirmation -> {
                        assertThat(confirmation.action()).contains("Person");
                        assertThat(confirmation.affectedFacts()).hasSize(1);
                    });

            Optional<Outcome> next = shell.execute("yes");
            assertThat(next.orElseThrow()).isInstanceOf(Outcome.Dropped.class);
        }
    }

    @Test
    void askEqualsNoneSkipsEvenTheLiveFactsQuestion() {
        try (Shell shell = new Shell()) {
            shell.changeSetting("ask", "none");
            shell.execute("declare Person\n    name : String\n    age : int\nend");
            // --force on the setup insert: US-57 made /insert answer to the same standing
            // policy, and what this test is about is the question the command under test asks.
            shell.execute("/insert --force Person(name = \"Ann\", age = 30)");

            Outcome result = shell.execute("/drop 1").orElseThrow();

            assertThat(result).isInstanceOf(Outcome.Dropped.class);
        }
    }
}
