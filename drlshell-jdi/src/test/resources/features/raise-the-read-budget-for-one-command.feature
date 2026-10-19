# Acceptance criteria for US-70, transcribed from its story file under docs/stories/, against a
# real service in its own JVM. "More facts than the default budget" is 2010 against 2000. That
# nothing is read for a budget that is not a positive count is asserted shell-side, against an
# engine that records every read (FactsMaxFactsTest).
Feature: Raise the read budget for one command

  Scenario: A listing larger than the default budget
    Given a working service holding 2010 Person facts
    And the shell is attached to it
    When I type "/facts --max-facts 2500"
    Then 2010 facts of type "Person" are listed

  Scenario: A listing larger than the default budget, on a quiet service
    Given a quiet service holding 2010 Person facts
    And the shell is attached to it
    And the shell waits at most "1s" for the service
    When I type "/facts --max-facts 2500"
    Then 2010 facts of type "Person" are listed

  Scenario: The raise lasts for one command
    Given a working service holding 2010 Person facts
    And the shell is attached to it
    When I type "/facts --max-facts 2500"
    Then 2010 facts of type "Person" are listed
    When I type "/facts"
    Then it is refused with "listing 2010 facts exceeds this machinery's own per-park budget of 2000 round trips"

  Scenario: Still refused past the budget I gave
    Given a working service holding 2010 Person facts
    And the shell is attached to it
    When I type "/facts --max-facts 2005"
    Then it is refused with "listing 2010 facts exceeds this machinery's own per-park budget of 2005 round trips"

  Scenario Outline: A budget that is not a positive count
    Given a working service holding 3 Person facts
    And the shell is attached to it
    When I type "/facts --max-facts <budget>"
    Then the answer says "is not a valid --max-facts value - expected a positive whole number of facts"

    Examples:
      | budget |
      | 0      |
      | -1     |
      | lots   |
