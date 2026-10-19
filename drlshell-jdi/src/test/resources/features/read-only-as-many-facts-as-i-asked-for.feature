# Acceptance criteria for US-68, transcribed from its story file under docs/stories/, against a
# real service in its own JVM. The story's "Order" is the service's Person type; "more facts than
# the listing budget" is 2010 against the budget of 2000. That nothing is read for a limit that is
# not a positive count is asserted shell-side, against an engine that records every read
# (FactsLimitTest): a transport offers no way to observe a read that did not happen.
Feature: Read only as many facts as I asked for

  Scenario: A handful, not all of them
    Given a working service holding 2010 Person facts
    And the shell is attached to it
    When I type "/facts --limit 20"
    Then 20 facts of type "Person" are listed
    And no fact it did not list was read

  Scenario: The listing says what it left out
    Given a working service holding 500 Person facts
    And the shell is attached to it
    When I type "/facts Person --limit 20"
    Then 20 facts of type "Person" are listed
    And the answer says "20 of 500 fact(s) listed, in no particular order; 480 not listed"

  Scenario: Fewer facts than the limit
    Given a working service holding 3 Person facts
    And the shell is attached to it
    When I type "/facts Person --limit 20"
    Then 3 facts of type "Person" are listed
    And the answer does not say "not listed"

  Scenario Outline: A limit that is not a positive count
    Given a working service holding 3 Person facts
    And the shell is attached to it
    When I type "/facts --limit <limit>"
    Then the answer says "is not a valid --limit value - expected a positive whole number of facts"

    Examples:
      | limit |
      | 0     |
      | -5    |
      | some  |

  Scenario: The same spelling on a local session
    Given a local session holding 500 facts of type "Order"
    When I type "/facts Order --limit 20"
    Then 20 facts of type "Order" are listed
    And the answer says "20 of 500 fact(s) listed, in no particular order; 480 not listed"
