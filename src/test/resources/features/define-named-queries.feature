# Acceptance criteria transcribed verbatim from docs/user-stories.adoc, US-10, as amended
# 2026-08-30 (see that file's own two NOTEs splitting off Tab completion, US-33 (not built), and
# named-query invocation, US-23 (built - see features/run-named-queries.feature)).
#
# The abstract "I enter a complete \"query ... end\" block" step carries a concrete docstring,
# the same shape DefineFunctionsSteps' own "I enter a complete DRL function declaration:"
# already established for US-09.
Feature: Define named queries
  As a rule author I want to define named queries, so that I can re-run the same
  interrogation of working memory as facts change.

  Scenario: Define a query
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    When I enter a complete "query ... end" block:
      """
      query "adults"(int minAge)
          $p : Person(age >= minAge)
      end
      """
    Then the query is compiled and confirmed with its name and parameter list
    And it appears in /rules

  Scenario: A parameterless query compiles just as a parameterized one does
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
      end
      """
    When the query declares no parameters:
      """
      query "everyone"()
          $p : Person()
      end
      """
    Then it is compiled and confirmed with its name and an empty parameter list
