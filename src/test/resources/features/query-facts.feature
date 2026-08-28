# Acceptance criteria transcribed from docs/user-stories.adoc, US-24 (as amended by task T1,
# docs/tasks/M1/us-24.adoc).
#
# "Named and ad-hoc forms are distinguished" is not transcribed here: no named query can exist
# until US-10 (define named queries) lands, so there is nothing yet for /query's argument to be
# distinguished from. /query's entire argument is read as ad-hoc patterns for the life of this
# story; see US-24's own NOTE in user-stories.adoc.
#
# "Full conditional-element support" is exercised through "not" below, rather than every
# construct the story names (or, forall, accumulate, from) — QueryRunnerTest's own component
# tests already exercise the raw pattern text surviving this class's rewriting unchanged for a
# representative case; this suite's own job is proving the real /query command reaches that
# component, not re-proving every construct a second time at this level.
Feature: Run an ad-hoc query
  As a rule author I want to type bare left-hand-side patterns and see what they match, so
  that I can debug a condition without wrapping it in a rule first.

  Scenario: Ad-hoc query over one pattern
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    And I type "/insert Person(name = \"Anna\", age = 31)"
    When I type "/query Person($n : name, age > 25)"
    Then matches are shown as a table with a column per bound variable
    And the temporary query is discarded, leaving no snippet behind

  Scenario: Joins and conjunctions
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    And a type "Order" has already been declared:
      """
      declare Order
          buyer : String
          total : double
      end
      """
    And I type "/insert Person(name = \"Anna\", age = 31)"
    And I type "/insert Order(buyer = \"Anna\", total = 120.00)"
    When I type "/query Person($n : name) and Order(buyer == $n, $t : total)"
    Then the join is evaluated and both bound variables become columns

  Scenario: Full conditional-element support
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    And a type "Order" has already been declared:
      """
      declare Order
          buyer : String
          total : double
      end
      """
    And I type "/insert Person(name = \"Anna\", age = 31)"
    When I type "/query Person($n : name) and not Order(buyer == $n)"
    Then they are evaluated exactly as they would be inside a rule

  Scenario: No bound variables
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    And I type "/insert Person(name = \"Anna\", age = 31)"
    When I type "/query Person(age > 25)"
    Then the shell binds each pattern's fact implicitly and shows those columns

  Scenario: Malformed patterns
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    When I type "/query Persn(age > 25)"
    Then the error is reported as in US-15
    And the session and its snippets are unchanged
