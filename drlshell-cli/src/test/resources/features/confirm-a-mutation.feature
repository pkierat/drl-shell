# Acceptance criteria for US-56, transcribed from its story file under docs/stories/.
#
# One deliberate, named deviation from the story's own generic "delete, update or drop" wording:
# /drop always needs local content (M18's own d-requires gate, D-attached), so it can never reach
# an attached session at all - CommandAvailability refuses it above dispatch before any
# confirmation could be asked. Every "attached" scenario below therefore mutates through
# /delete, an SPI-only command that genuinely can run against either kind of session; /drop is
# used only for "One question, not two", which is inherently about a local DECLARE's own live
# facts. D-28 carries this same note.
Feature: Confirm a mutation you may not mean
  As a rule author with a shell attached to somebody else's running engine, I want to be asked
  before I change that engine's working memory, so that a command I typed for my own scratch
  session cannot quietly take effect on a live service.

  Scenario: Mutating an attached session asks first
    Given the session I am addressing is "attached, read-write"
    And a fact is live in it
    When I delete it
    Then I am asked to confirm
    And nothing has changed yet

  Scenario: Mutating a local session does not ask
    Given the session I am addressing is "local"
    And a fact is live in it
    When I delete it
    Then it happens immediately

  Scenario: Answering no leaves everything as it was
    Given the session I am addressing is "attached, read-write"
    And a fact is live in it
    And I have asked to delete it
    When I respond "no"
    Then the fact is still live

  Scenario: --force answers yes without asking
    Given the session I am addressing is "attached, read-write"
    And a fact is live in it
    When I delete it with "--force"
    Then it happens without a question

  Scenario Outline: --ask sets which mutations are confirmed
    Given a shell started with "<policy>"
    And the session I am addressing is "<kind>"
    And a fact is live in it
    When I delete it
    Then I am <asked> to confirm

    Examples:
      | policy       | kind                 | asked      |
      | --ask=none   | local                | not asked  |
      | --ask=none   | attached, read-write | not asked  |
      | --ask=local  | local                | asked      |
      | --ask=local  | attached, read-write | not asked  |
      | --ask=remote | local                | not asked  |
      | --ask=remote | attached, read-write | asked      |
      | --ask=all    | local                | asked      |
      | --ask=all    | attached, read-write | asked      |

  Scenario: The policy can be changed without restarting
    Given the session I am addressing is "attached, read-write"
    And a fact is live in it
    When I set the confirmation policy to "all"
    And I delete it
    Then I am asked to confirm
    When I respond "no"
    And I set the confirmation policy to "none"
    And I delete it
    Then it happens immediately
    When I try to set the confirmation policy to "bogus"
    Then it is refused, naming the four recognised values

  Scenario: One question, not two
    Given the session I am addressing is "local"
    And a type with a live fact exists
    And I set the confirmation policy to "all"
    When I drop the type
    Then I am asked once, and the question names both what is dropped and what is retracted

  Scenario: A read-only attachment refuses before it asks
    Given the session I am addressing is "attached, read-only"
    And a fact is live in it
    When I try to delete it
    Then it is refused for being read-only
    And no confirmation was ever asked
