# US-60: Wait for the service rather than give up on it.
#
# The shell-level proof, against the fake connector - WaitDeadlineOverrideIT (drlshell-jdi)
# proves the ambient deadline actually reaches a real park; WaitAnnouncementTest proves the
# "waiting..." line. This suite proves --wait/--set wait/d-forever's refusal from the author's
# own point of view: what a command answers, not how JdiAttachment gets there.

Feature: Wait for the service rather than give up on it
  As a rule author attached to a service that is between pieces of work, I want a command that
  waits for the engine to wait as long as I mean it to, and to stop the instant I say so, so that
  a quiet moment in the service is not indistinguishable from a broken one.

  Background:
    Given a service I am attached to

  Scenario: An explicit bound is accepted
    When I run "/facts --wait 30s"
    Then the command answers normally, not refused

  Scenario: Waiting forever is refused where nobody is present to interrupt it
    Given nobody is present to answer a confirmation
    When I run "/facts --wait forever"
    Then it is refused, naming that nobody is present to interrupt an unbounded wait

  Scenario: A bounded wait is accepted even where nobody is present to interrupt it
    Given nobody is present to answer a confirmation
    When I run "/facts --wait 24h"
    Then the command answers normally, not refused

  Scenario: The standing default is settable
    When I set the standing wait to "45s"
    Then a later read with no --wait of its own still answers normally

  Scenario: /set wait forever is refused under the same condition
    Given nobody is present to answer a confirmation
    When I try to set the standing wait to "forever"
    Then it is refused, naming that nobody is present to interrupt an unbounded wait

  Scenario: A local session is unbothered
    Given I switch to the local session and declare a type
    When I run "/agenda --wait forever"
    Then the command answers normally, not refused
