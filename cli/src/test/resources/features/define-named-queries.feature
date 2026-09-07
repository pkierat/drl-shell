# Acceptance criteria for US-10, transcribed from its story file under docs/stories/.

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
