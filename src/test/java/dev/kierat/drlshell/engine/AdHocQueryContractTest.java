package dev.kierat.drlshell.engine;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.kie.api.definition.type.FactType;
import org.kie.api.runtime.KieSession;
import org.kie.api.runtime.rule.QueryResults;
import org.kie.api.runtime.rule.QueryResultsRow;

/**
 * Pins what {@code KieSession.getQueryResults} actually returns for a transient, ad-hoc
 * query (solution-design.adoc D-10) — verified against this project's own {@code kie-api}
 * version (US-24 task T2, P-3), not assumed from `IncrementalRuleBaseTest`'s own
 * {@code transientQueryRoundTrip}, which only ever exercised one bound field and never
 * checked row count, identifier order, or a query added before a matching fact was ever
 * fired over.
 *
 * <p>These are characterization tests of Drools, not of this project's code, the same
 * standing {@code IncrementalRuleBaseTest} already has.
 */
class AdHocQueryContractTest {

    private static final String DECLARE_PERSON = """
            package shell;
            declare Person
                name : String
                age  : int
            end
            """;

    private static Object person(FactType type, String name, int age) {
        try {
            Object fact = type.newInstance();
            type.set(fact, "name", name);
            type.set(fact, "age", age);
            return fact;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static int rowCount(QueryResults results) {
        int count = 0;
        for (QueryResultsRow ignored : results) {
            count++;
        }
        return count;
    }

    @Nested
    @DisplayName("binding contract for an explicitly bound pattern")
    class ExplicitBinding {

        @Test
        @DisplayName("a whole-fact binding's row value is the live fact instance, not a rendering of it")
        void wholeFactBindingIsTheLiveInstance() {
            SessionFixture fixture = new SessionFixture();
            fixture.write("declare-person", DECLARE_PERSON);
            assertThat(fixture.buildAll()).isEmpty();
            KieSession session = fixture.newSession();
            FactType type = fixture.factType("Person");
            Object ann = person(type, "Ann", 30);
            session.insert(ann);
            session.fireAllRules(); // C-10: prime before the first query for this type is added

            fixture.write("adhoc", """
                    package shell;
                    query "$adhoc$1"()
                        $p : Person($n : name, $a : age)
                    end
                    """);
            assertThat(fixture.incrementalBuild("adhoc").getAddedMessages()).isEmpty();
            fixture.promote();

            QueryResults results = fixture.session().getQueryResults("$adhoc$1");
            assertThat(rowCount(results)).isEqualTo(1);
            QueryResultsRow row = results.iterator().next();
            assertThat(row.get("$p")).as("the whole-fact binding is the live instance itself")
                    .isSameAs(ann);
            assertThat(row.get("$n")).isEqualTo("Ann");
            assertThat(row.get("$a")).isEqualTo(30);

            fixture.close();
        }

        @Test
        @DisplayName("getIdentifiers()'s order tracks the identifier names, not their position in the pattern text")
        void identifierOrderIsNotDeclarationOrder() {
            SessionFixture fixture = new SessionFixture();
            fixture.write("declare-person", DECLARE_PERSON);
            assertThat(fixture.buildAll()).isEmpty();
            KieSession session = fixture.newSession();
            session.insert(person(fixture.factType("Person"), "Ann", 30));
            session.fireAllRules();

            // $p is declared first in the text; $n and $a are nested inside it.
            fixture.write("adhoc", """
                    package shell;
                    query "$adhoc$2"()
                        $p : Person($n : name, $a : age)
                    end
                    """);
            assertThat(fixture.incrementalBuild("adhoc").getAddedMessages()).isEmpty();
            fixture.promote();

            List<String> identifiers = List.of(fixture.session().getQueryResults("$adhoc$2").getIdentifiers());
            assertThat(identifiers)
                    .as("found empirically: NOT [$p, $n, $a] (declaration order) — $p, the "
                            + "whole-fact binding declared first, does not sort first. A caller "
                            + "must not treat this array's order as the pattern's own "
                            + "declaration order (solution-design.adoc D-10's own warning)")
                    .containsExactlyInAnyOrder("$p", "$n", "$a")
                    .isNotEqualTo(List.of("$p", "$n", "$a"));

            fixture.close();
        }
    }

    @Nested
    @DisplayName("a fully unbound pattern")
    class UnboundPattern {

        @Test
        @DisplayName("getIdentifiers() reports none for a pattern with no binding at all")
        void noIdentifiersForAnUnboundPattern() {
            SessionFixture fixture = new SessionFixture();
            fixture.write("declare-person", DECLARE_PERSON);
            assertThat(fixture.buildAll()).isEmpty();
            KieSession session = fixture.newSession();
            session.insert(person(fixture.factType("Person"), "Ann", 30));
            session.fireAllRules();

            fixture.write("adhoc", """
                    package shell;
                    query "$adhoc$3"()
                        Person(age > 25)
                    end
                    """);
            assertThat(fixture.incrementalBuild("adhoc").getAddedMessages()).isEmpty();
            fixture.promote();

            QueryResults results = fixture.session().getQueryResults("$adhoc$3");
            assertThat(results.getIdentifiers())
                    .as("no binding was written, so there is nothing for QueryRunner to read "
                            + "a column out of without synthesizing one itself")
                    .isEmpty();
            assertThat(rowCount(results)).isEqualTo(1);

            fixture.close();
        }
    }

    /**
     * Found spiking `US-24` task `T2`: `C-10` (a fact inserted but never fired over is matched
     * twice by the first construct later added for it) is not specific to a rule. It reproduces
     * identically for a query — the first ad-hoc query added incrementally for a type double
     * -counts every fact of that type still waiting on its first fire, whether or not the
     * query's own pattern carries a binding.
     */
    @Nested
    @DisplayName("C-10 also affects the first query added for a type, not only the first rule")
    class C10AppliesToQueriesToo {

        @Test
        @DisplayName("two facts, never fired, then the first query added for their type: 4 rows, not 2")
        void unfiredFactsAreDoubleCountedByTheFirstQueryAddedForThem() {
            SessionFixture fixture = new SessionFixture();
            fixture.write("declare-person", DECLARE_PERSON);
            assertThat(fixture.buildAll()).isEmpty();
            KieSession session = fixture.newSession();
            FactType type = fixture.factType("Person");
            session.insert(person(type, "Ann", 30));
            session.insert(person(type, "Bob", 40));
            // Deliberately no fireAllRules() here — the exact C-10 trigger sequence.

            fixture.write("adhoc", """
                    package shell;
                    query "$adhoc$4"()
                        Person(age > 25)
                    end
                    """);
            assertThat(fixture.incrementalBuild("adhoc").getAddedMessages()).isEmpty();
            fixture.promote();

            assertThat(rowCount(fixture.session().getQueryResults("$adhoc$4")))
                    .as("C-10, reproduced for a query: both facts are still double-counted")
                    .isEqualTo(4);

            fixture.close();
        }

        @Test
        @DisplayName("a dummy, otherwise-unread binding on the pattern does not avoid the doubling on its own")
        void aDummyBindingAloneDoesNotFixIt() {
            SessionFixture fixture = new SessionFixture();
            fixture.write("declare-person", DECLARE_PERSON);
            assertThat(fixture.buildAll()).isEmpty();
            KieSession session = fixture.newSession();
            FactType type = fixture.factType("Person");
            session.insert(person(type, "Ann", 30));
            session.insert(person(type, "Bob", 40));

            fixture.write("adhoc", """
                    package shell;
                    query "$adhoc$5"()
                        $dummy : Person(age > 25)
                    end
                    """);
            assertThat(fixture.incrementalBuild("adhoc").getAddedMessages()).isEmpty();
            fixture.promote();

            assertThat(rowCount(fixture.session().getQueryResults("$adhoc$5")))
                    .as("this rules out 'no binding' as C-10's own trigger for a query — it is "
                            + "the same defect as the rule case, about a new terminal node "
                            + "meeting facts no prior construct has propagated through, not "
                            + "about whether the pattern happens to bind anything")
                    .isEqualTo(4);

            fixture.close();
        }

        @Test
        @DisplayName("priming with fireAllRules() once, before the query is added, closes it — C-10's own fix")
        void primingBeforeTheQueryIsAddedClosesIt() {
            SessionFixture fixture = new SessionFixture();
            fixture.write("declare-person", DECLARE_PERSON);
            assertThat(fixture.buildAll()).isEmpty();
            KieSession session = fixture.newSession();
            FactType type = fixture.factType("Person");
            session.insert(person(type, "Ann", 30));
            session.insert(person(type, "Bob", 40));

            session.fireAllRules(); // C-10's own workaround, applied here for a query

            fixture.write("adhoc", """
                    package shell;
                    query "$adhoc$6"()
                        Person(age > 25)
                    end
                    """);
            assertThat(fixture.incrementalBuild("adhoc").getAddedMessages()).isEmpty();
            fixture.promote();

            assertThat(rowCount(fixture.session().getQueryResults("$adhoc$6")))
                    .as("the same priming Shell.submitRule already applies for a rule (US-21 "
                            + "task T2) closes the identical defect for a query")
                    .isEqualTo(2);

            fixture.close();
        }
    }
}
