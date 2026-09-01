# Acceptance criteria transcribed from docs/user-stories.adoc, US-27 (as amended by task T1,
# docs/tasks/M3/us-27.adoc - the original "Drop a type still in use" scenario is now two:
# "Drop a type with live facts" and "Drop a definition another definition depends on").
Feature: Drop a snippet
  As a rule author I want to remove a definition, so that I can eliminate a rule from the
  scenario without resetting the whole session.

  Scenario: Drop by snippet id
    Given a type "Person" has already been declared:
      """
      declare Person
          age : int
      end
      """
    And a rule "adult" already exists:
      """
      rule "adult"
      when
          $p : Person(age >= 18)
      then
      end
      """
    And I type "/insert Person(age = 30)"
    When I type "/drop 2"
    Then the definition is removed from the KieBase and the removal is confirmed
    And working memory is preserved
    And it no longer fires or appears in /rules

  Scenario: Drop by name
    Given a type "Person" has already been declared:
      """
      declare Person
          age : int
      end
      """
    And a rule "adult" already exists:
      """
      rule "adult"
      when
          $p : Person(age >= 18)
      then
      end
      """
    When I type "/drop rule \"adult\""
    Then the named definition is dropped

  Scenario: Drop a type with live facts
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    And I type "/insert Person(name = \"Ann\", age = 30)"
    When I type "/drop 1"
    Then the shell warns which facts will be retracted
    And requires confirmation, or "--force", before proceeding

  Scenario: Confirming a drop with live facts retracts them and drops the type
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    And I type "/insert Person(name = \"Ann\", age = 30)"
    And I type "/drop 1"
    When I answer "yes"
    Then the type is dropped and the fact is retracted

  Scenario: Drop a definition another definition depends on
    Given a type "Person" has already been declared:
      """
      declare Person
          age : int
      end
      """
    And a rule "adult" already exists:
      """
      rule "adult"
      when
          $p : Person(age >= 18)
      then
      end
      """
    When I drop the type declaration
    Then the shell refuses, naming the rule and its snippet id
    And the dependent rule is still in force

  Scenario: Drop an unknown snippet
    When I type "/drop 99"
    Then an error is reported and nothing changes
