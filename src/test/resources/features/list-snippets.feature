# Acceptance criteria transcribed from docs/user-stories.adoc, US-26 (as amended by task T1,
# docs/tasks/M3/us-26.adoc).
Feature: List the session's snippets
  As a rule author I want to see everything I have defined, so that I can find the snippet I
  need to drop or edit.

  Scenario: List active snippets
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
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
    When I type "/list"
    Then every active snippet is listed with its id, kind and source text
    And superseded and rejected snippets are omitted

  Scenario: List everything
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    And I declare "Person" again:
      """
      declare Person
          name  : String
          age   : int
          email : String
      end
      """
    When I type "/list --all"
    Then superseded snippets are also shown, marked as overwritten or dropped

  Scenario: Filter by kind
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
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
    When I type "/list rules"
    Then only the rule snippet is listed
    When I type "/list types"
    Then only the type snippet is listed

  Scenario: Show one snippet
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    When I type "/list 1"
    Then the full source of snippet 1 is printed verbatim, ready to copy

  Scenario: Empty session
    When I type "/list"
    Then "/list" reports that nothing is defined
