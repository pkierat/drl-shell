# US-62: Group several actions into one watch.
#
# The real breakpoint mechanism (one location per phase, held-park reuse, the hold-budget
# watchdog) is proved against a real target by drlshell-jdi's own AwaitBoundaryIT. This suite
# proves the block's own state machine - the new buffer mode, its refusals, the single
# confirmation - against the fake connector, scripting Engine#await's own answer per scenario.

Feature: Group several actions into one watch
  As a rule author watching a live service, I want to arm several actions against one operation
  boundary and see all of them run together at that moment, so that "before and after" is one
  block instead of a race between two separate commands.

  Background:
    Given a service I am attached to

  Scenario: A triggered block runs every action and reports together
    When I open a watch block with "--wait 30s"
    And I add "/facts --after=fire" to the block
    And I add "/globals --after=fire" to the block
    And I close the watch block
    Then the block completed, and both actions ran
    And the service was resumed

  Scenario: An untriggered wait reports plainly
    Given the service will not trigger the next wait
    When I open a watch block with "--wait 30s"
    And I add "/facts --after=fire" to the block
    And I close the watch block
    Then the shell reports that nothing was triggered
    And the service was not resumed

  Scenario: A line with no trigger is refused at /end
    When I open a watch block with "--wait 30s"
    And I add "/facts" to the block
    And I close the watch block
    Then the block is refused, naming that the line has no trigger
    And nothing was armed

  Scenario: Actions on two different operations are refused at /end
    When I open a watch block with "--wait 30s"
    And I add "/facts --after=fire" to the block
    And I add "/globals --after=insert" to the block
    And I close the watch block
    Then the block is refused, naming that it must trigger on one operation

  Scenario: /cancel discards the block
    When I open a watch block with "--wait 30s"
    And I add "/facts --after=fire" to the block
    And I cancel the block
    Then the block is discarded
    And I can open a fresh watch block afterward

  Scenario: A block with a mutating action asks once before running
    When I open a watch block with "--wait 30s"
    And I add "/insert --after=fire Person(name = \"Cy\")" to the block
    And I close the watch block
    Then I am asked to confirm, listing the mutating action
    And nothing has been inserted until I answer

  Scenario: Answering yes runs the confirmed block exactly once
    When I open a watch block with "--wait 30s"
    And I add "/insert --after=fire Person(name = \"Cy\")" to the block
    And I close the watch block
    And I answer the question with "yes"
    Then the fact is in the service's working memory
    And the service was resumed

  Scenario: A purely reading block never asks
    When I open a watch block with "--wait 30s"
    And I add "/facts --after=fire" to the block
    And I close the watch block
    Then nothing is asked

  Scenario: Unavailable on a local session
    Given I switch to the local session and declare a type
    When I run "/watch"
    Then it is refused as unavailable
