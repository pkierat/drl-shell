# US-58: Find the commands that are not commands.
#
# /session and /connect are answered by SessionRouter, above Shell.execute, because minting or
# switching a session needs SessionRegistry and no single Shell is ever handed one (D-1, D-7).
# That is unchanged here. What this feature proves is that being answered up there costs nothing
# in discoverability: each declares itself to CommandRegistry exactly as every other command does,
# so /help's listing, /help <name> and the spelling correction all see it without a second,
# hand-maintained table anywhere.

Feature: Find the commands that are not commands
  As a rule author, I want /session and /connect to be listed, explained and mistyped like every
  other command, so that the two features this release exists for are discoverable from inside
  the shell rather than only from its documentation.

  Scenario: The listing includes the commands the router answers
    When I list the commands
    Then "/session" and "/connect" are listed, each under a topic, each with a summary

  Scenario: One command's own help
    When I ask for help on "connect"
    Then I get its full syntax and an example
    And the syntax names the "--mode" it requires

  Scenario: A router command with no arguments says how to use it
    When I type "/connect" with nothing after it
    Then I am given its usage line, never told the command does not exist

  Scenario: A mistyped router command is suggested like any other
    When I mistype it as "/sesion"
    Then "session" is among the suggestions

  Scenario: Being listed does not make them session commands
    Given a second session named "other"
    When I address "/session" at another session
    Then it is refused as a command that belongs to the shell
    And the session the shell is addressing is still the first one

  Scenario: The router still answers them
    When I list the live sessions through the router
    Then the sessions are listed, exactly as they were before they were ever listed in /help
