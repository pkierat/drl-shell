package dev.kierat.drlshell.engine;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.kie.api.builder.Message;

/**
 * Pins which DRL construct kinds actually share a name space, and which merely look as though
 * they might. Asserts Drools' behaviour, not this project's - {@link ImportContractTest}'s and
 * {@link GlobalContractTest}'s own discipline.
 *
 * <p>Measured across every pair of {@code declare}/{@code rule}/{@code query}/{@code function}/
 * {@code global}, in both orders (post-M11 review {@code V1}). <b>Exactly two pairs collide:</b>
 * {@code rule}/{@code query} ({@code C-15}'s own consequence - {@code KiePackage.getRules()}
 * silently includes queries) and {@code declare}/{@code function} (a DRL function compiles to a
 * holder class named after the function, colliding with a declared type's generated class). The
 * other eight coexist.
 *
 * <p>This is the authority behind {@code SnippetKind.namespace()}, which encodes exactly one
 * rule: <em>the shell supersedes a name when the engine refuses to let two definitions of it
 * coexist, and never otherwise.</em> Before {@code V1} the shell treated all ten pairs as
 * colliding, so defining a rule named {@code Person} silently destroyed a declared type of that
 * name - a supersession the engine never asked for.
 *
 * <p><b>Every case here drives {@link RuleBase}, never a bare {@code buildAll()}, and that is
 * load-bearing rather than incidental</b> - see {@link ColdBuildDisagrees}.
 */
class CrossKindNameContractTest {

    /** Present in every fixture so a rule or query has something legal to match on. */
    private static final String PRELUDE = "package shell;\ndeclare Ping n : int end\n";

    private static String resourceFor(String kind) {
        return switch (kind) {
            case "declare" -> "package shell;\ndeclare Foo\n  age : int\nend\n";
            case "rule" -> "package shell;\nrule \"Foo\" when Ping() then end\n";
            case "query" -> "package shell;\nquery \"Foo\"()\n  $p : Ping()\nend\n";
            case "function" -> "package shell;\nfunction int Foo(int x) { return x; }\n";
            case "global" -> "package shell;\nglobal java.lang.String Foo;\n";
            default -> throw new IllegalArgumentException(kind);
        };
    }

    @Nested
    @DisplayName("the two pairs that share one name space")
    class Collide {

        @Test
        @DisplayName("rule and query - C-15's own consequence, in both orders")
        void ruleAndQueryCollide() {
            assertThat(install("rule", "query")).contains("Duplicate rule name");
            assertThat(install("query", "rule")).contains("Duplicate rule name");
        }

        @Test
        @DisplayName("declare and function - a function's holder class takes the type's name, in both orders")
        void declareAndFunctionCollide() {
            assertThat(install("declare", "function")).contains("can't declare a different set of fields");
            assertThat(install("function", "declare")).contains("can't declare a different set of fields");
        }
    }

    @Nested
    @DisplayName("the eight pairs that do not")
    class Coexist {

        @Test
        @DisplayName("a declared type coexists with a rule, a query and a global of the same name")
        void aDeclaredTypeCoexistsWithRulesQueriesAndGlobals() {
            assertThat(install("declare", "rule")).isNull();
            assertThat(install("declare", "query")).isNull();
            assertThat(install("declare", "global")).isNull();
        }

        @Test
        @DisplayName("a function coexists with a rule, a query and a global of the same name")
        void aFunctionCoexistsWithRulesQueriesAndGlobals() {
            assertThat(install("rule", "function")).isNull();
            assertThat(install("query", "function")).isNull();
            assertThat(install("function", "global")).isNull();
        }

        @Test
        @DisplayName("a global coexists with a rule and a query of the same name")
        void aGlobalCoexistsWithRulesAndQueries() {
            assertThat(install("rule", "global")).isNull();
            assertThat(install("query", "global")).isNull();
        }
    }

    @Nested
    @DisplayName("a cold buildAll() is not a substitute for the live path")
    class ColdBuildDisagrees {

        /**
         * The reason every other case in this file drives {@link RuleBase}. This is {@code C-1}'s
         * own already-recorded trap - "a cold {@code buildAll()} shows every half green and
         * proves nothing" - reaching a second, unrelated question, and it produced a wrong
         * answer once already: the first measurement taken for {@code SnippetKind.namespace()}
         * was a cold one, concluded that {@code declare} and {@code function} coexist, and was
         * only caught because the shell-level test built on it failed.
         */
        @Test
        @DisplayName("declare + function compiles clean cold, and is refused through a live container")
        void declareAndFunctionCompileCleanColdButNotLive() {
            List<Message> cold;
            try (SessionFixture fixture = new SessionFixture()) {
                fixture.write("prelude", PRELUDE)
                        .write("a", resourceFor("declare"))
                        .write("b", resourceFor("function"));
                cold = SessionFixture.capturingConsoleReturning(fixture::buildAll);
            }

            assertThat(cold)
                    .as("one cold buildAll() over both resources at once: no complaint at all")
                    .isEmpty();
            assertThat(install("declare", "function"))
                    .as("the identical two resources, added one at a time to a live container")
                    .contains("can't declare a different set of fields");
        }
    }

    /**
     * Installs both kinds under the one name {@code Foo}, one resource at a time, through the
     * live two-phase path the shell itself uses.
     *
     * @return the second install's own first failure message, or {@code null} if both installed
     *     cleanly
     */
    private static String install(String first, String second) {
        try (RuleBase ruleBase = new RuleBase()) {
            ruleBase.add("src/main/resources/shell/prelude.drl", PRELUDE);
            assertThat(ruleBase.add("src/main/resources/shell/a.drl", resourceFor(first)))
                    .as("the first of the pair must always install cleanly")
                    .isInstanceOf(RuleBase.BuildResult.Success.class);

            RuleBase.BuildResult result = ruleBase.add("src/main/resources/shell/b.drl", resourceFor(second));
            if (result instanceof RuleBase.BuildResult.Rejected(List<RuleBase.BuildFailure> failures)) {
                return failures.getFirst().message();
            }
            return null;
        }
    }
}
