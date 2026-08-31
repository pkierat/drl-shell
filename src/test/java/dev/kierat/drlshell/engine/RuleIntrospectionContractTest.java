package dev.kierat.drlshell.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.drools.base.definitions.rule.impl.RuleImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.kie.api.definition.KieDefinition.KnowledgeType;
import org.kie.api.definition.KiePackage;
import org.kie.api.definition.rule.Rule;

/**
 * Pins C-15: {@code kie-api}'s own {@code Rule} exposes neither salience nor agenda group,
 * {@code getRules()} includes queries, and {@code RuleImpl} — the internal class {@code
 * RuleBaseInspector} casts to instead — behaves identically under whichever engine profile
 * built this test run ({@code classic-engine} by default, {@code drools-engine} under
 * {@code -Pexecutable-model}; {@code mvn verify}/{@code mvn -Pexecutable-model verify} both
 * run this class). Asserts Drools' own behaviour, not this project's code — the same standing
 * as every other characterization test in this package (`C-1`–`C-14`), and the same rule when
 * it fails: the engine changed, do not adjust the assertion.
 */
class RuleIntrospectionContractTest {

    private RuleBase ruleBase;

    @AfterEach
    void closeRuleBase() {
        if (ruleBase != null) {
            ruleBase.close();
        }
    }

    private static String p(int n) {
        return "src/main/resources/shell/snippet-" + n + ".drl";
    }

    @Test
    @DisplayName("kie-api's own Rule declares neither getSalience nor getAgendaGroup")
    void kieApiRuleExposesNeitherSalienceNorAgendaGroup() {
        assertThatThrownBy(() -> Rule.class.getMethod("getSalience"))
                .isInstanceOf(NoSuchMethodException.class);
        assertThatThrownBy(() -> Rule.class.getMethod("getAgendaGroup"))
                .isInstanceOf(NoSuchMethodException.class);
    }

    @Test
    @DisplayName("the runtime Rule object is RuleImpl, which does expose both")
    void theRuntimeRuleObjectIsRuleImpl() {
        ruleBase = new RuleBase();
        ruleBase.add(p(1), "package shell;\ndeclare Person\n age : int\nend\n");
        ruleBase.add(p(2), "package shell;\nrule \"adult\"\n salience 10\nwhen\n Person(age >= 18)\nthen\nend\n");

        Rule rule = onlyRule(ruleBase.kiePackage().orElseThrow());

        assertThat(rule).isInstanceOf(RuleImpl.class);
        RuleImpl impl = (RuleImpl) rule;
        assertThat(impl.getSalienceValue()).isEqualTo(10);
        assertThat(impl.getAgendaGroup()).isEqualTo("MAIN");
        assertThat(impl.isMainAgendaGroup()).isTrue();
    }

    /**
     * Drives {@link SessionFixture} directly, never {@link RuleBase} — {@code
     * RuleBase.checkAgendaGroupAttribute} (M7, C-11) now refuses this exact rule at submission,
     * so a {@code RuleBase}-routed version of this test would prove nothing about {@code
     * RuleImpl} any more. This class's own header already states the discipline that matters
     * here: assert Drools' own behaviour, not this project's code.
     */
    @Test
    @DisplayName("an explicit agenda-group is readable through RuleImpl without ever firing "
            + "(C-11 is about fireAllRules(), not introspection)")
    void anExplicitAgendaGroupIsReadableWithoutFiring() {
        try (SessionFixture fixture = new SessionFixture()) {
            fixture.write("declare-person", "package shell;\ndeclare Person\n age : int\nend\n")
                    .write("vip", "package shell;\nrule \"vip\"\n agenda-group \"special\"\nwhen\n Person()\nthen\nend\n");
            assertThat(fixture.buildAll()).isEmpty();
            fixture.newSession();

            RuleImpl impl = (RuleImpl) onlyRule(fixture.session().getKieBase().getKiePackage("shell"));

            assertThat(impl.getAgendaGroup()).isEqualTo("special");
            assertThat(impl.isMainAgendaGroup()).isFalse();
        }
    }

    @Test
    @DisplayName("getRules() includes queries, and instanceof Query is not a reliable way to "
            + "exclude them — getKnowledgeType() is the one reliable, kie-api-only filter")
    void getRulesIncludesQueriesAndInstanceofQueryIsUnreliable() {
        ruleBase = new RuleBase();
        ruleBase.add(p(1), "package shell;\ndeclare Person\n age : int\nend\n");
        ruleBase.add(p(2), "package shell;\nrule \"adult\"\nwhen\n Person(age >= 18)\nthen\nend\n");
        ruleBase.add(p(3), "package shell;\nquery \"adults\"(int minAge)\n $p : Person(age >= minAge)\nend\n");

        KiePackage kp = ruleBase.kiePackage().orElseThrow();

        assertThat(kp.getRules()).hasSize(2);
        assertThat(kp.getQueries()).hasSize(1);
        long realRules = kp.getRules().stream().filter(r -> r.getKnowledgeType() == KnowledgeType.RULE).count();
        assertThat(realRules).isEqualTo(1);
    }

    private static Rule onlyRule(KiePackage kp) {
        return kp.getRules().stream()
                .filter(r -> r.getKnowledgeType() == KnowledgeType.RULE)
                .findFirst().orElseThrow();
    }
}
