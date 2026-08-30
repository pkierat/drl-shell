# Acceptance criteria transcribed from docs/user-stories.adoc, US-28 (as amended by task T1,
# docs/tasks/M3/us-28.adoc).
Feature: Inspect the compiled rule base
  As a rule author I want a summary of what the engine currently holds, so that I can confirm
  the rule base matches my mental model.

  Scenario: Overview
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
    When I type "/rules"
    Then rules are listed with their name, agenda group, salience and snippet id
    And declared types, queries, functions, globals and imports are summarised by count

  Scenario: Detail for one rule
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
          salience 10
      when
          $p : Person(age >= 18)
      then
      end
      """
    When I type "/rules adult"
    Then that rule's attributes and source are shown

  Scenario: List types
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    And "com.acme.pricing.Order" is on the session classpath
    And I type "import com.acme.pricing.Order"
    When I type "/types"
    Then declared and imported types are listed with their fields and their origin
