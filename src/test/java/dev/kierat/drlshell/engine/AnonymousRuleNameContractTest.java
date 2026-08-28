package dev.kierat.drlshell.engine;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Collection;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.kie.api.builder.Message;
import org.kie.api.definition.rule.Rule;

/**
 * Pins C-9: whether a rule with no name compiles, and what a generated name may safely
 * contain (US-08 task T3). A characterization test of Drools, not of this project's code,
 * for the same reason the rest of {@code engine/} is: {@code T3}'s anonymous-rule scheme
 * depends on both findings and must be revisited if a Drools upgrade changes either.
 */
class AnonymousRuleNameContractTest {

    private static final String DECLARE_PERSON = """
            package shell;
            declare Person
                name : String
                age  : int
            end
            """;

    @Test
    @DisplayName("a rule with no name token at all is rejected outright, not defaulted")
    void whollyNamelessRuleIsRejected() {
        try (SessionFixture fixture = new SessionFixture()) {
            fixture.write("anon", DECLARE_PERSON + """
                    rule
                    when
                        $p : Person(age >= 18)
                    then
                    end
                    """);

            var errors = fixture.buildAll();

            assertThat(errors)
                    .as("a name token — bare or quoted — is grammatically required; the "
                            + "shell must never submit a rule without one and rely on the "
                            + "engine to default it")
                    .isNotEmpty();
        }
    }

    @Test
    @DisplayName("an empty quoted name is accepted, but installs a rule no tooling could name")
    void emptyQuotedNameIsAcceptedButUnusable() {
        try (SessionFixture fixture = new SessionFixture()) {
            fixture.write("anon", DECLARE_PERSON + """
                    rule ""
                    when
                        $p : Person(age >= 18)
                    then
                    end
                    """);

            assertThat(fixture.buildAll()).isEmpty();
            assertThat(ruleNames(fixture))
                    .as("an empty string is a legal DRL rule name, not a signal the shell "
                            + "could treat as 'no name was given' after the fact — the check "
                            + "has to happen on the shell's own input, before this point")
                    .containsExactly("");
        }
    }

    @Test
    @DisplayName("a $-prefixed name compiles whether quoted or bare, correcting an earlier "
            + "assumption")
    void dollarPrefixedNameCompilesQuotedOrBare() {
        try (SessionFixture quoted = new SessionFixture()) {
            quoted.write("anon", DECLARE_PERSON + """
                    rule "$anon$1"
                    when
                        $p : Person(age >= 18)
                    then
                    end
                    """);
            assertThat(quoted.buildAll()).isEmpty();
            assertThat(ruleNames(quoted)).containsExactly("$anon$1");
        }

        try (SessionFixture bare = new SessionFixture()) {
            bare.write("anon", DECLARE_PERSON + """
                    rule $anon$1
                    when
                        $p : Person(age >= 18)
                    then
                    end
                    """);

            assertThat(bare.buildAll())
                    .as("correction: a bare DRL rule name is a single lexer token that may "
                            + "itself start with '$' — the same reason '$p' works as a "
                            + "pattern binding everywhere else in DRL. An earlier draft of "
                            + "solution-design.adoc assumed '$' could not start a bare "
                            + "identifier; it can. The anonymous-name scheme therefore rests "
                            + "on the same convention D-10 already accepts for ad-hoc "
                            + "queries, not on a grammar guarantee")
                    .isEmpty();
            assertThat(ruleNames(bare)).containsExactly("$anon$1");
        }
    }

    private static Collection<String> ruleNames(SessionFixture fixture) {
        return fixture.newSession().getKieBase().getKiePackage("shell").getRules().stream()
                .map(Rule::getName)
                .toList();
    }
}
