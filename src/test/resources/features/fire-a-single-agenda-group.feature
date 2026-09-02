# Acceptance criteria transcribed from docs/user-stories.adoc, US-22.
#
# "Runaway rules can be interrupted" is not this story's own scope (US-21's own deferred
# fragment, still unbuilt) - nothing here touches interrupting a blocking /fire.
Feature: Fire a single agenda group
  As a rule author I want to fire one agenda group at a time, so that I can step through a
  multi-phase rule flow and see the effect of each phase.

  Background:
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """

  Scenario: Focus one group
    Given a rule "validate" already exists:
      """
      rule "validate"
          agenda-group "validate"
      when
          $p : Person(age >= 18)
      then
      end
      """
    And a rule "price" already exists:
      """
      rule "price"
          agenda-group "price"
      when
          $p : Person(age >= 18)
      then
      end
      """
    And a rule "audit" already exists:
      """
      rule "audit"
      when
          $p : Person(age >= 18)
      then
      end
      """
    And I type "/insert Person(name = \"Ann\", age = 30)"
    When I type "/fire --agenda-group validate"
    Then only rules in agenda group "validate" fire
    And the shell reports which group was focused and what fired
    And the ungrouped rule "audit" is left unfired

  Scenario: Inspect the agenda
    Given a rule "adult" already exists:
      """
      rule "adult"
      when
          $p : Person(age >= 18)
      then
      end
      """
    And I type "/insert Person(name = \"Ann\", age = 30)"
    When I type "/agenda"
    Then pending activations are listed, grouped by agenda group, in firing order
    And each entry shows the rule name and the facts it matched

  Scenario: Unknown group
    Given a rule "adult" already exists:
      """
      rule "adult"
      when
          $p : Person(age >= 18)
      then
      end
      """
    And I type "/insert Person(name = \"Ann\", age = 30)"
    When I type "/fire --agenda-group nosuchgroup"
    Then a warning states that the group has no rules
    And nothing fires

  Scenario: Salience is honoured
    Given a rule "low" already exists:
      """
      rule "low"
          salience 1
      when
          $p : Person(age >= 18)
      then
          System.out.println("low");
      end
      """
    And a rule "high" already exists:
      """
      rule "high"
          salience 10
      when
          $p : Person(age >= 18)
      then
          System.out.println("high");
      end
      """
    And I type "/insert Person(name = \"Ann\", age = 30)"
    When I type "/fire"
    Then the per-rule report lists them in the order they actually fired
