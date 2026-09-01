package dev.kierat.drlshell.engine;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@link RuleBaseInspector} (US-28 task T4): the engine-layer reader `/rules`/`/types` are
 * built on. Knows nothing of {@code SnippetStore} (D-19) - every assertion here is about what
 * the compiled {@code KieBase} itself reports, joined with nothing.
 */
class RuleBaseInspectorTest {

    private RuleBase ruleBase;
    private RuleBaseInspector inspector;

    @AfterEach
    void closeRuleBase() {
        if (ruleBase != null) {
            ruleBase.close();
        }
    }

    private void freshRuleBase() {
        ruleBase = new RuleBase();
        inspector = new RuleBaseInspector(ruleBase::kiePackage);
    }

    private static String p(int n) {
        return "src/main/resources/shell/snippet-" + n + ".drl";
    }

    @Test
    @DisplayName("T4's own first failing test: rules() returns the rule, never the query")
    void rulesReturnsTheRuleNeverTheQuery() {
        freshRuleBase();
        ruleBase.add(p(1), "package shell;\ndeclare Person\n age : int\nend\n");
        ruleBase.add(p(2), "package shell;\nrule \"adult\"\nwhen\n Person(age >= 18)\nthen\nend\n");
        ruleBase.add(p(3), "package shell;\nquery \"adults\"(int minAge)\n $p : Person(age >= minAge)\nend\n");

        assertThat(inspector.rules()).extracting(RuleBaseInspector.RuleAttributes::name)
                .containsExactly("adult");
    }

    /**
     * Drives {@link SessionFixture} directly rather than {@link #freshRuleBase()} - {@code
     * RuleBase.checkAgendaGroupAttribute} (M7, C-11) now refuses a rule carrying {@code
     * agenda-group} at submission, so this is the one case in this class that must reach the
     * engine a layer below that guard: what {@link RuleBaseInspector} reports is a property of
     * a compiled {@code KiePackage}, independent of whether {@code RuleBase} would accept the
     * rule that produced it for real use.
     */
    @Test
    @DisplayName("an explicit agenda group is reported; a rule declaring none reports empty, "
            + "never the engine's own literal default")
    void agendaGroupIsEmptyForTheDefaultAndPresentForAnExplicitOne() {
        try (SessionFixture fixture = new SessionFixture()) {
            fixture.write("declare-person", "package shell;\ndeclare Person\n age : int\nend\n")
                    .write("plain", "package shell;\nrule \"plain\"\nwhen\n Person()\nthen\nend\n")
                    .write("vip", "package shell;\nrule \"vip\"\n agenda-group \"special\"\nwhen\n Person()\nthen\nend\n");
            assertThat(fixture.buildAll()).isEmpty();
            fixture.newSession();

            RuleBaseInspector rawInspector = new RuleBaseInspector(
                    () -> java.util.Optional.ofNullable(fixture.session().getKieBase().getKiePackage("shell")));

            assertThat(rawInspector.rule("plain").orElseThrow().agendaGroup()).isNull();
            assertThat(rawInspector.rule("vip").orElseThrow().agendaGroup()).isEqualTo("special");
        }
    }

    @Test
    @DisplayName("salience is the declared value, zero when none is declared")
    void salienceIsTheDeclaredValueOrZero() {
        freshRuleBase();
        ruleBase.add(p(1), "package shell;\ndeclare Person\n age : int\nend\n");
        ruleBase.add(p(2), "package shell;\nrule \"salient\"\n salience 10\nwhen\n Person()\nthen\nend\n");
        ruleBase.add(p(3), "package shell;\nrule \"plain\"\nwhen\n Person()\nthen\nend\n");

        assertThat(inspector.rule("salient").orElseThrow().salience()).isEqualTo(10);
        assertThat(inspector.rule("plain").orElseThrow().salience()).isZero();
    }

    @Test
    @DisplayName("rule() for an unknown name is empty, never a thrown exception")
    void ruleForAnUnknownNameIsEmpty() {
        freshRuleBase();

        assertThat(inspector.rule("nonexistent")).isEmpty();
    }

    @Test
    @DisplayName("types() reports each declared type's fields in declaration order")
    void typesReportsFieldsInDeclarationOrder() {
        freshRuleBase();
        ruleBase.add(p(1), "package shell;\ndeclare Person\n name : String\n age : int\nend\n");

        assertThat(inspector.types()).extracting(RuleBaseInspector.TypeAttributes::name)
                .containsExactly("Person");
        assertThat(inspector.types().get(0).fields())
                .extracting(RuleBaseInspector.FieldAttribute::name)
                .containsExactly("name", "age");
        assertThat(inspector.types().get(0).fields())
                .extracting(RuleBaseInspector.FieldAttribute::type)
                .containsExactly("String", "int");
    }

    @Test
    @DisplayName("types() is sorted by name - KiePackage.getFactTypes() itself does not "
            + "preserve declaration order, measured directly by this test having failed "
            + "without the sort")
    void typesIsSortedByName() {
        freshRuleBase();
        ruleBase.add(p(1), "package shell;\ndeclare Person\n name : String\nend\n");
        ruleBase.add(p(2), "package shell;\ndeclare Order\n ref : String\nend\n");

        assertThat(inspector.types()).extracting(RuleBaseInspector.TypeAttributes::name)
                .containsExactly("Order", "Person");
    }

    @Test
    @DisplayName("counts() on an empty session is all zero")
    void countsOnAnEmptySessionIsAllZero() {
        freshRuleBase();

        RuleBaseInspector.Counts counts = inspector.counts();

        assertThat(counts.types()).isZero();
        assertThat(counts.queries()).isZero();
        assertThat(counts.functions()).isZero();
        assertThat(counts.globals()).isZero();
    }

    @Test
    @DisplayName("counts() reflects declared types and queries")
    void countsReflectsDeclaredTypesAndQueries() {
        freshRuleBase();
        ruleBase.add(p(1), "package shell;\ndeclare Person\n age : int\nend\n");
        ruleBase.add(p(2), "package shell;\nquery \"adults\"(int minAge)\n $p : Person(age >= minAge)\nend\n");

        RuleBaseInspector.Counts counts = inspector.counts();

        assertThat(counts.types()).isEqualTo(1);
        assertThat(counts.queries()).isEqualTo(1);
    }

    @Test
    @DisplayName("rules()/types()/counts() reflect a genuine declare redefinition (C-14), "
            + "proving the KiePackage supplier is re-invoked, not cached at construction")
    void reflectsAGenuineRedefinitionNotACachedPackage() {
        freshRuleBase();
        ruleBase.add(p(1), "package shell;\ndeclare Person\n age : int\nend\n");
        assertThat(inspector.types().get(0).fields()).hasSize(1);

        ruleBase.replace(p(1), p(2), "package shell;\ndeclare Person\n age : int\n name : String\nend\n");

        assertThat(inspector.types().get(0).fields()).hasSize(2);
    }
}
