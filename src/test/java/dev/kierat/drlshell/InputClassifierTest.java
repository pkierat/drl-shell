package dev.kierat.drlshell;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.stream.Stream;

import dev.kierat.drlshell.InputClassifier.Classification;
import dev.kierat.drlshell.definitions.SnippetKind;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Pins {@link InputClassifier}'s contract (solution-design.adoc D-6): kind and completeness
 * only, never validity. Every case here is something the compiler would also accept or
 * reject on its own terms — the classifier's job is only to know when to stop buffering.
 */
class InputClassifierTest {

    @Test
    @DisplayName("T3's first failing test: 'declare Person' alone is DRL/DECLARE and "
            + "incomplete; adding a field and 'end' completes it")
    void declarePersonAloneIsIncompleteUntilEndIsSeen() {
        assertThat(InputClassifier.classify("declare Person"))
                .isEqualTo(new Classification.Incomplete(SnippetKind.DECLARE));

        assertThat(InputClassifier.classify("""
                declare Person
                    age : int
                end
                """))
                .isEqualTo(new Classification.Complete(SnippetKind.DECLARE));
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("shapes")
    @DisplayName("classification by shape")
    void classifiesEachShapeCorrectly(String label, String buffer, Classification expected) {
        assertThat(InputClassifier.classify(buffer)).as(label).isEqualTo(expected);
    }

    static Stream<Arguments> shapes() {
        Classification declareComplete = new Classification.Complete(SnippetKind.DECLARE);
        Classification declareIncomplete = new Classification.Incomplete(SnippetKind.DECLARE);
        Classification ruleComplete = new Classification.Complete(SnippetKind.RULE);
        Classification ruleIncomplete = new Classification.Incomplete(SnippetKind.RULE);
        Classification queryComplete = new Classification.Complete(SnippetKind.QUERY);
        Classification functionComplete = new Classification.Complete(SnippetKind.FUNCTION);
        Classification functionIncomplete = new Classification.Incomplete(SnippetKind.FUNCTION);
        Classification importComplete = new Classification.Complete(SnippetKind.IMPORT);
        Classification globalComplete = new Classification.Complete(SnippetKind.GLOBAL);
        Classification command = new Classification.Command();
        Classification unknown = new Classification.Unknown();

        return Stream.of(
                // ---- commands: always complete, never buffered ----
                Arguments.of("a command", "/insert Person(name = \"Ann\")", command),
                Arguments.of("a bare slash", "/", command),

                // ---- unknown input: complete immediately, so a typo can't trap the prompt ----
                Arguments.of("an unrecognized word", "2 + 2", unknown),
                Arguments.of("a near-miss keyword", "declar Person", unknown),
                Arguments.of("empty input", "", unknown),

                // ---- import / global: single-line, terminated by end of line (US-06) ----
                // The semicolon is optional in DRL — measured, both forms compile and resolve
                // identically — so both must classify Complete. Requiring it was this
                // classifier's own rule, and it left the unterminated form buffering forever.
                // US-11 inherits the global half of this fix; it is pinned here so that story
                // does not have to rediscover it.
                Arguments.of("a complete import", "import java.util.List;", importComplete),
                Arguments.of("an import with no semicolon", "import java.util.List", importComplete),
                Arguments.of("a static import with no semicolon",
                        "import static java.lang.Math.max", importComplete),
                Arguments.of("a complete global", "global java.util.List sink;", globalComplete),
                Arguments.of("a global with no semicolon", "global java.util.List sink", globalComplete),

                // ---- declare: end-terminated ----
                Arguments.of("declare with no body yet", "declare Person", declareIncomplete),
                Arguments.of("a complete single-line declaration", "declare Marker end", declareComplete),
                Arguments.of("a complete multi-line declaration", """
                        declare Person
                            name : String
                            age  : int
                        end
                        """, declareComplete),

                // ---- rule: end-terminated, with a Java-like consequence ----
                Arguments.of("rule with no end yet", """
                        rule "adult"
                        when
                            $p : Person(age >= 18)
                        then
                        """, ruleIncomplete),
                Arguments.of("a complete rule", """
                        rule "adult"
                        when
                            $p : Person(age >= 18)
                        then
                            System.out.println($p.getName());
                        end
                        """, ruleComplete),
                Arguments.of("a complete rule whose consequence contains braces", """
                        rule "r"
                        when
                            $p : Person()
                        then
                            java.util.List<String> xs = new java.util.ArrayList<>() {};
                        end
                        """, ruleComplete),
                Arguments.of("an anonymous rule with no name at all classifies as RULE just "
                        + "like a named one (US-08 task T3) - naming it is Shell's job, not "
                        + "the classifier's", """
                        rule
                        when
                            $p : Person(age >= 18)
                        then
                        end
                        """, ruleComplete),
                Arguments.of("an anonymous rule with no end yet is incomplete, same as a "
                        + "named one", """
                        rule
                        when
                            $p : Person(age >= 18)
                        then
                        """, ruleIncomplete),

                // ---- query: end-terminated ----
                Arguments.of("a complete query", """
                        query "adults"()
                            $p : Person(age >= 18)
                        end
                        """, queryComplete),

                // ---- function: BRACE-terminated, not end-terminated (verified: DRL functions
                //      use Java-style bodies) ----
                Arguments.of("function with the body not yet closed", """
                        function String hello(String name) {
                            return "Hello " + name;
                        """, functionIncomplete),
                Arguments.of("a complete function", """
                        function String hello(String name) {
                            return "Hello " + name;
                        }
                        """, functionComplete),
                Arguments.of("a complete function with a nested block", """
                        function int classify(int age) {
                            if (age >= 18) {
                                return 1;
                            }
                            return 0;
                        }
                        """, functionComplete),

                // ---- "end" masked by strings, comments and text blocks must not terminate ----
                Arguments.of("'end' inside a string literal, before the real terminator", """
                        rule "r"
                        when
                            $p : Person()
                        then
                            System.out.println("end");
                        end
                        """, ruleComplete),
                Arguments.of("only the string-masked 'end', with no real terminator yet", """
                        rule "r"
                        when
                            $p : Person()
                        then
                            System.out.println("end");
                        """, ruleIncomplete),
                Arguments.of("'end' inside a line comment", """
                        rule "r"
                        when
                            $p : Person()
                        then
                            // end of story
                            doSomething();
                        end
                        """, ruleComplete),
                Arguments.of("'end' inside a block comment, including across lines", """
                        rule "r"
                        when
                            $p : Person()
                        then
                            /*
                             * end
                             */
                            doSomething();
                        end
                        """, ruleComplete),
                Arguments.of("'end' inside a text block", """
                        rule "r"
                        when
                            $p : Person()
                        then
                            String s = ""\"
                            end
                            ""\";
                        end
                        """, ruleComplete)
        );
    }
}
