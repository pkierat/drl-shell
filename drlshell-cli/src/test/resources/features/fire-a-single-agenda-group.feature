# Acceptance criteria for US-22, transcribed from its story file under docs/stories/.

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
    And I type:
      """
      /insert Person(name = "Ann", age = 30)
      """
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
    And I type:
      """
      /insert Person(name = "Ann", age = 30)
      """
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
    And I type:
      """
      /insert Person(name = "Ann", age = 30)
      """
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
    And I type:
      """
      /insert Person(name = "Ann", age = 30)
      """
    When I type "/fire"
    Then the per-rule report lists them in the order they actually fired

  Scenario: An id retracted before the working memory was replaced
    Given a rule "retire" already exists:
      """
      rule "retire"
      when
          $p : Person(age < 0)
      then
          delete($p);
      end
      """
    And I type:
      """
      /insert Person(name = "Ann", age = 30)
      """
    And I type:
      """
      /insert Person(name = "Old", age = -1)
      """
    And I type "/fire"
    When I define a rule carrying an agenda group:
      """
      rule "grouped"
          agenda-group "g"
      when
          Person()
      then
      end
      """
    And I type "/facts $2"
    Then the shell reports that "$2" belongs to a working memory that no longer exists
    And "$1" still addresses the carried-over fact "Ann"

  Scenario: An assigned global keeps its value when the working memory is replaced
    Given a global "java.util.List auditLog" has already been declared
    And I type:
      """
      /global auditLog = new java.util.ArrayList(java.util.List.of("kept"))
      """
    And I type:
      """
      /insert Person(name = "Ann", age = 30)
      """
    When I define a rule carrying an agenda group:
      """
      rule "grouped"
          agenda-group "g"
      when
          Person()
      then
      end
      """
    And I type "/globals"
    Then the global "auditLog" is listed with the value "[kept]"
