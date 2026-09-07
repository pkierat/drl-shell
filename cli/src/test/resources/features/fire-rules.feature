# Acceptance criteria for US-21, transcribed from its story file under docs/stories/.

Feature: Fire the rules
  As a rule author I want rules to run only when I say so, so that I control exactly which
  state the engine sees and can set up a scenario in several steps.

  Scenario: Fire all rules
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
          System.out.println($p.getName() + " is an adult");
      end
      """
    And I type:
      """
      /insert Person(name = "Anna", age = 30)
      """
    When I type "/fire"
    Then fireAllRules is called on the session
    And the number of activations fired is reported, with a per-rule breakdown
    And any output produced by consequences appears in the terminal

  Scenario: Nothing to fire
    When I type "/fire" with no eligible activations
    Then the shell prints:
      """
      0 rule(s) fired
      """

  Scenario: An invalid bound is rejected, never silently treated as unbounded
    When I type "/fire abc"
    Then the shell prints:
      """
      Warning: 'abc' is not a valid activation bound - expected a non-negative integer
      """

  Scenario: Bound the number of activations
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
          // observed through the fired count alone; no consequence output needed here
      end
      """
    And I type:
      """
      /insert Person(name = "Ann", age = 30)
      """
    And I type:
      """
      /insert Person(name = "Bob", age = 40)
      """
    When I type "/fire 1"
    Then at most 1 activations fire
    And the shell states whether the limit was reached and activations remain
    When I type "/fire"
    Then the remaining activation fires, proving nothing was silently lost

  Scenario: A consequence throws
    Given a type "Counter" has already been declared:
      """
      declare Counter
          value : int
      end
      """
    And a rule "increment" already exists:
      """
      rule "increment"
          salience 20
      when
          $c : Counter(value == 0)
      then
          modify($c) { setValue(1) }
      end
      """
    And a rule "boom" already exists:
      """
      rule "boom"
          salience 10
      when
          Counter(value == 1)
      then
          throw new IllegalStateException("kaboom");
      end
      """
    And I type "/insert Counter(value = 0)"
    When I type "/fire"
    Then the rule name and the exception message are reported
    And the facts already modified by earlier activations keep their state
    And the session remains usable

  Scenario: A fact inserted before its rule still fires exactly once
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    And I type:
      """
      /insert Person(name = "Ann", age = 30)
      """
    And a rule "adult" already exists:
      """
      rule "adult"
      when
          $p : Person(age >= 18)
      then
          System.out.println($p.getName() + " is an adult");
      end
      """
    When I type "/fire"
    Then "adult" fires exactly 1 time
