package dev.kierat.drlshell;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.kie.api.definition.type.FactType;
import org.kie.api.runtime.KieSession;
import org.kie.api.runtime.rule.FactHandle;

import dev.kierat.drlshell.definitions.PreambleBuilder;
import dev.kierat.drlshell.engine.RuleBase;
import dev.kierat.drlshell.memory.FactHandleRegistry;

/**
 * T4 (US-19): {@link PatternAddress} in isolation - a real {@link RuleBase}, no {@code Shell},
 * the same seam {@code QueryRunnerTest} already established for a component one layer below
 * the command surface.
 */
class PatternAddressTest {

    private static final PreambleBuilder.Preamble PREAMBLE = PreambleBuilder.build(List.of(), List.of());
    private static final Runnable ALWAYS_PRIME = () -> {
    };
    private static final String DECLARE_PERSON = """
            package shell;
            declare Person
                name : String
                age  : int
            end
            """;

    private final RuleBase ruleBase = new RuleBase();
    private final FactHandleRegistry registry = new FactHandleRegistry();

    PatternAddressTest() {
        assertThat(ruleBase.add("src/main/resources/shell/declare-person.drl", DECLARE_PERSON))
                .isInstanceOf(RuleBase.BuildResult.Success.class);
    }

    @AfterEach
    void closeRuleBase() {
        ruleBase.close();
    }

    private Object person(String name, int age) throws Exception {
        FactType type = ruleBase.factType("Person").orElseThrow();
        Object fact = type.newInstance();
        type.set(fact, "name", name);
        type.set(fact, "age", age);
        return fact;
    }

    private PatternAddress.Resolution resolve(String pattern, boolean all) {
        return PatternAddress.resolve(ruleBase, ALWAYS_PRIME, () -> PREAMBLE, registry,
                ruleBase.session(), pattern, all, "/delete's argument");
    }

    @Test
    @DisplayName("T4's own first failing test: exactly one match, all=false, resolves to that one entry")
    void oneMatchResolves() throws Exception {
        Object ann = person("Ann", 30);
        FactHandle handle = ruleBase.session().insert(ann);
        int id = registry.assign(handle);
        ruleBase.session().fireAllRules();

        PatternAddress.Resolution resolution = resolve("Person(name == \"Ann\")", false);

        assertThat(resolution).isInstanceOfSatisfying(PatternAddress.Resolution.Resolved.class,
                resolved -> assertThat(resolved.entries())
                        .extracting(FactHandleRegistry.Entry::id).containsExactly(id));
    }

    @Test
    @DisplayName("two matches, all=false, is Ambiguous naming both ids in match order")
    void twoMatchesWithoutAllIsAmbiguous() throws Exception {
        FactHandle annHandle = ruleBase.session().insert(person("Ann", 12));
        FactHandle bobHandle = ruleBase.session().insert(person("Bob", 15));
        int annId = registry.assign(annHandle);
        int bobId = registry.assign(bobHandle);
        ruleBase.session().fireAllRules();

        PatternAddress.Resolution resolution = resolve("Person(age < 18)", false);

        assertThat(resolution).isInstanceOfSatisfying(PatternAddress.Resolution.Ambiguous.class,
                ambiguous -> assertThat(ambiguous.matchingIds()).containsExactlyInAnyOrder(annId, bobId));
    }

    @Test
    @DisplayName("two matches, all=true, is Resolved with both entries")
    void twoMatchesWithAllIsResolved() throws Exception {
        FactHandle annHandle = ruleBase.session().insert(person("Ann", 12));
        FactHandle bobHandle = ruleBase.session().insert(person("Bob", 15));
        registry.assign(annHandle);
        registry.assign(bobHandle);
        ruleBase.session().fireAllRules();

        PatternAddress.Resolution resolution = resolve("Person(age < 18)", true);

        assertThat(resolution).isInstanceOfSatisfying(PatternAddress.Resolution.Resolved.class,
                resolved -> assertThat(resolved.entries()).hasSize(2));
    }

    @Test
    @DisplayName("zero matches, either value of all, is NoMatches")
    void zeroMatchesIsNoMatches() {
        assertThat(resolve("Person(age > 999)", false)).isInstanceOf(PatternAddress.Resolution.NoMatches.class);
        assertThat(resolve("Person(age > 999)", true)).isInstanceOf(PatternAddress.Resolution.NoMatches.class);
    }

    @Test
    @DisplayName("a fact inserted by a rule's own consequence, never through assign(), is "
            + "still addressable by pattern")
    void aConsequenceInsertedFactIsAddressable() throws Exception {
        // Simulates a rule's own consequence: the engine hands back a real, live handle
        // that never passes through FactHandleRegistry.assign - reconcile is what US-16/20
        // already use to close this gap for /facts; PatternAddress must do the same.
        ruleBase.session().insert(person("Ann", 30));
        ruleBase.session().fireAllRules();

        PatternAddress.Resolution resolution = resolve("Person(name == \"Ann\")", false);

        assertThat(resolution).isInstanceOfSatisfying(PatternAddress.Resolution.Resolved.class,
                resolved -> assertThat(resolved.entries()).hasSize(1));
    }

    @Test
    @DisplayName("two patterns joined by and is Invalid, naming the shape it refuses")
    void notASinglePatternIsInvalid() {
        PatternAddress.Resolution resolution =
                resolve("Person(name == \"Ann\") and Person(age > 10)", false);

        assertThat(resolution).isInstanceOfSatisfying(PatternAddress.Resolution.Invalid.class,
                invalid -> assertThat(invalid.message()).isNotBlank());
    }

    @Test
    @DisplayName("an unresolvable type is Invalid, naming the real compiler's own diagnostic")
    void unresolvableTypeIsInvalid() {
        PatternAddress.Resolution resolution = resolve("Ghost(x == 1)", false);

        assertThat(resolution).isInstanceOfSatisfying(PatternAddress.Resolution.Invalid.class,
                invalid -> assertThat(invalid.message()).containsIgnoringCase("ghost"));
    }

    @Test
    @DisplayName("T4's own first failing test (US-11b, D4): a constraint slot given an "
            + "assignment is refused before it ever reaches the compiler, naming the argument "
            + "as a constraint pattern, with no leaked synthetic-query text")
    void assignmentInConstraintSlotIsInvalidBeforeReachingTheCompiler() {
        int resourcesBefore = ruleBase.kiePackage().map(pkg -> pkg.getRules().size()).orElse(0);

        PatternAddress.Resolution resolution = resolve("Person(name = \"Ann\")", false);

        assertThat(resolution).isInstanceOfSatisfying(PatternAddress.Resolution.Invalid.class, invalid -> {
            assertThat(invalid.message()).contains("=");
            assertThat(invalid.message()).contains("==");
            assertThat(invalid.message()).contains("/delete's argument");
            assertThat(invalid.message()).contains("constraint pattern");
            assertThat(invalid.message()).contains("name == \"Ann\"");
            assertThat(invalid.message()).doesNotContain("ERR");
            assertThat(invalid.message()).doesNotContainIgnoringCase("query");
        });
        // Nothing was ever built: the guard runs before QueryRunner.matchFacts, not merely
        // before its message is shown.
        assertThat(ruleBase.kiePackage().map(pkg -> pkg.getRules().size()).orElse(0)).isEqualTo(resourcesBefore);
    }

    @Test
    @DisplayName("post-M8 review S7: a from-sourced pattern is Invalid, not an internal error - "
            + "addressRewrite accepts it as one base pattern, but its match is never a fact in "
            + "working memory, so session.getFactHandle(fact) answers null and there is no "
            + "FactHandleRegistry id to resolve it to")
    void fromSourcedPatternIsInvalidNotAnInternalError() {
        PatternAddress.Resolution resolution = resolve(
                "Integer() from java.util.Collections.singletonList(1)", false);

        assertThat(resolution).isInstanceOfSatisfying(PatternAddress.Resolution.Invalid.class,
                invalid -> assertThat(invalid.message()).isNotBlank());
    }

    @Test
    @DisplayName("a genuine comparison in the constraint slot is unaffected by the new guard")
    void genuineComparisonInConstraintSlotIsUnaffected() throws Exception {
        FactHandle handle = ruleBase.session().insert(person("Ann", 30));
        int id = registry.assign(handle);
        ruleBase.session().fireAllRules();

        PatternAddress.Resolution resolution = resolve("Person(age >= 18)", false);

        assertThat(resolution).isInstanceOfSatisfying(PatternAddress.Resolution.Resolved.class,
                resolved -> assertThat(resolved.entries())
                        .extracting(FactHandleRegistry.Entry::id).containsExactly(id));
    }
}
