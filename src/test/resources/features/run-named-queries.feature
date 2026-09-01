# Acceptance criteria transcribed from docs/user-stories.adoc, US-23.
#
# "Named and ad-hoc forms are distinguished" (US-24's own scenario, picked back up by this
# story per US-24's own NOTE) is not re-transcribed here - QueryFactsSteps' existing suite
# already proves the ad-hoc path still runs unchanged for a declared-type pattern, and this
# story's own "Invoke with arguments" scenario proves the named path is reached for a query
# name - together they are the distinction, without a scenario asserting the negative twice.
Feature: Run a named query
  As a rule author I want to invoke a query I defined earlier, so that I can check that it
  returns what my application expects.

  Scenario: Invoke with arguments
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    And I enter a complete "query ... end" block:
      """
      query "adults"(int minAge)
          $p : Person(age >= minAge)
      end
      """
    And I type "/insert Person(name = \"Anna\", age = 31)"
    When I type "/query adults(18)"
    Then the query runs against current working memory
    And results are shown as a table with one column per bound declaration
    And the row count is printed

  Scenario: Invoke without arguments, as a bare name
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
      end
      """
    And I enter a complete "query ... end" block:
      """
      query "everyone"()
          $p : Person()
      end
      """
    And I type "/insert Person(name = \"Anna\")"
    When I type "/query everyone"
    Then the query runs

  Scenario: Invoke without arguments, with empty parens
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
      end
      """
    And I enter a complete "query ... end" block:
      """
      query "everyone"()
          $p : Person()
      end
      """
    And I type "/insert Person(name = \"Anna\")"
    When I type "/query everyone()"
    Then the query runs

  Scenario: Output holes are accepted, written as "?out"
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    And I enter a complete "query ... end" block:
      """
      query "between"(int lo, String label)
          $p : Person(age == lo, name == label)
      end
      """
    And I type "/insert Person(name = \"Bob\", age = 40)"
    When I type "/query between(?out, \"Bob\")"
    Then it is treated as an output position and appears as a result column

  Scenario: Output holes are accepted, written as "_"
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    And I enter a complete "query ... end" block:
      """
      query "between"(int lo, String label)
          $p : Person(age == lo, name == label)
      end
      """
    And I type "/insert Person(name = \"Bob\", age = 40)"
    When I type "/query between(_, \"Bob\")"
    Then it is treated as an output position and appears as a result column

  Scenario: Wrong arity
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    And I enter a complete "query ... end" block:
      """
      query "adults"(int minAge)
          $p : Person(age >= minAge)
      end
      """
    When I type "/query adults()"
    Then an error states the expected signature
    And no query is run

  Scenario: Wrong argument type
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    And I enter a complete "query ... end" block:
      """
      query "adults"(int minAge)
          $p : Person(age >= minAge)
      end
      """
    And I type "/insert Person(name = \"Anna\", age = 31)"
    When I type "/query adults(\"eighteen\")"
    Then an error states the expected signature
    And no query is run

  Scenario: Queries never mutate
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    And I enter a complete "query ... end" block:
      """
      query "adults"(int minAge)
          $p : Person(age >= minAge)
      end
      """
    And I type "/insert Person(name = \"Anna\", age = 31)"
    When I type "/query adults(18)"
    Then working memory is unchanged and no rule fires
