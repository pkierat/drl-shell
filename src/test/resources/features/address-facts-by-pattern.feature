# Acceptance criteria transcribed from docs/user-stories.adoc, US-19.
#
# The story's own "Ambiguous pattern is refused" scenario covers both /delete and /update
# under one "When I use that pattern in /delete or /update" - split into two concrete
# scenarios here, the same reason insert-facts.feature's own header already gives for a
# comparable case: one Gherkin scenario cannot hold two distinct commands.
#
# "Pattern matches nothing" is elliptical in the story's own text (no explicit Given/When) -
# transcribed here against /delete, the simpler of the two commands the story names.
Feature: Address facts by pattern instead of by id
  As a rule author I want to name a fact by what it looks like, so that I do not have to look
  up its id first.

  Scenario: Unique pattern match
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    And I type "/insert Person(name = \"Ann\", age = 30)"
    When I type "/delete Person(name == \"Ann\")"
    Then that fact is retracted and its id is reported

  Scenario: Pattern update
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    And I type "/insert Person(name = \"Ann\", age = 30)"
    When I type "/update Person(name == \"Ann\") Person(name = \"Ann\", age = 31)"
    Then the matched fact is replaced by the new value, as in US-17
    And the changed fields are reported
    And the engine is notified

  Scenario: Ambiguous pattern is refused in /delete
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    And I type "/insert Person(name = \"Ann\", age = 12)"
    And I type "/insert Person(name = \"Bob\", age = 15)"
    And I type "/insert Person(name = \"Cid\", age = 16)"
    When I type "/delete Person(age < 18)"
    Then the shell refuses to act
    And it lists the matching ids and suggests --all
    And working memory is unchanged

  Scenario: Ambiguous pattern is refused in /update
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    And I type "/insert Person(name = \"Ann\", age = 12)"
    And I type "/insert Person(name = \"Bob\", age = 15)"
    And I type "/insert Person(name = \"Cid\", age = 16)"
    When I type "/update Person(age < 18) Person(name = \"?\", age = 0)"
    Then the shell refuses to act
    And it lists the matching ids and suggests --all
    And working memory is unchanged

  Scenario: Explicit bulk operation
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    And I type "/insert Person(name = \"Ann\", age = 12)"
    And I type "/insert Person(name = \"Bob\", age = 15)"
    And I type "/insert Person(name = \"Cid\", age = 20)"
    When I type "/delete --all Person(age < 18)"
    Then every matching fact is retracted and the count is reported

  Scenario: Pattern matches nothing
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    When I type "/delete Person(age > 999)"
    Then the shell reports zero matches as a warning, not an error
    And working memory is still empty
