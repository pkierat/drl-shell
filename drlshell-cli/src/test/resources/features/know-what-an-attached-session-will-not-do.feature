# US-43: Know what an attached session will not do.
#
# Added by the post-M19 whole-tree review (finding Y9), alongside attach-to-an-engine.feature and
# for the same reason: this story shipped in M18 with no acceptance feature at all.
#
# The three states this story exists for - available, reduced, unavailable - are asserted through
# /help's own marking and through what a command answers, which is the same pair of readers
# CommandAvailability serves in the shipped code, so a divergence between them would fail here.

Feature: Know what an attached session will not do
  As a rule author, I want every command that cannot work against an attached session - or that
  works differently there - to say so when I use it and when I ask for help, so that I am never
  guessing which half of the shell I am holding.

  Background:
    Given a service holding facts "Ann" and "Bo"
    And I am addressing an attachment to it

  Scenario: An unavailable command explains itself
    When I run "/list", which needs content only a local session has
    Then it reports why, and names commands that are available instead
    And nothing about the session changed

  Scenario: A command that works differently says so when it answers
    When I run "/facts Person(name == \"Ann\")"
    Then the facts are filtered by the shell rather than by the engine
    And the answer says so, naming what that filter cannot do

  Scenario: A mutating pattern command degrades the same way, rather than failing
    When I run "/delete Person(name == \"Ann\")"
    Then the fact is retracted, and the answer says the match was the shell's own
    And the other fact is still live

  Scenario: Help tells the truth about the current session
    When I ask for help
    Then "/facts" is marked reduced, "/list" is marked unavailable, and "/help" is marked available

  Scenario: Help can describe a session I am not currently addressing
    Given I switch back to the local session
    When I ask for help addressed at the attachment
    Then "/list" is marked unavailable, describing the attachment rather than the session I am in

  Scenario: A reduced or refused answer names which session it came from
    When I run "/list", which needs content only a local session has
    Then the answer names the session it came from

  Scenario: The sessions I did not detach are unaffected
    Given I switch back to the local session
    When I ask for help
    Then every command is available, exactly as it is in a shell with no attachment at all
