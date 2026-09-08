# Acceptance criteria for US-55, transcribed from its story file under docs/stories/. This
# feature proves the part provable with two local sessions and no connector - creation,
# switching, closing and aliasing (T-3) - directly against SessionRouter, the seam above
# Shell.execute Q-19's D-1 obliges. --session addressing (T-4), the prompt (T-5) and completion
# (T-7) are proved where those tasks land. T-6 - qualified ids - was designed and dropped
# (2026-09-08, see the story's own amendment and D-26); the scenario below is what replaced its
# two, and it asserts the invariant that survived: an id can never reach another session.

Feature: More than one session in one shell
  As a rule author I want to keep several sessions open at once, switch between them, and give
  them names, so that I can compare what one rule base does with what another does without
  losing either.

  Scenario: A shell with one session looks exactly as it always did
    When I list the live sessions
    Then exactly one session is listed
    And it is the one addressed

  Scenario: Start a second local session
    Given a fact is already live in the addressed session
    When I ask for a new local session
    Then the new session holds no facts of its own
    And the session I was in still holds its own fact
    And the session I was in is still the one addressed

  Scenario: Switch which session commands address
    Given a second local session exists
    When I switch the address to the other session
    Then the switch is reported, naming the session now addressed
    And the newly addressed session is the one now current

  Scenario: An unknown session is refused, and nothing is addressed differently
    When I try to address a session that is not live
    Then it is refused, naming every session that is live
    And the address does not change

  Scenario: Give a session a name, and use it
    When I create a new session aliased "api"
    Then its alias may be used to address it
    And the session listing shows both its id and its alias

  Scenario Outline: An ambiguous alias is refused when it is given
    When I try to create a new session aliased "<alias>"
    Then it is refused, naming what is wrong with it
    And no session was created

    Examples:
      | alias |
      | local |
      | 42    |
      | #api  |
      | new   |

  Scenario: Renaming a session
    Given a second local session exists
    When I rename it to "scratch"
    Then the alias "scratch" may be used to address it

  Scenario: Closing a session that is not addressed
    Given a second local session exists
    When I close the session I am not addressing
    Then it is no longer among the live sessions
    And the address does not change

  Scenario: Closing the addressed session names the new one addressed
    Given a second local session exists
    When I switch the address to the other session
    And I close the session now addressed
    Then the shell tells me which session is now addressed

  Scenario: The last session cannot be closed
    When I try to close the only live session
    Then it is refused, saying a shell always has a session
    And it is still listed

  Scenario: Address one command at another session without switching
    Given a second local session exists
    When I insert a fact addressed at the other session
    Then it is answered by that session
    And the session I am addressing has not changed

  Scenario: An unknown session named with --session is refused, and nothing is run
    When I insert a fact addressed at a session that is not live
    Then it is refused, naming every session that is live
    And nothing was inserted anywhere

  Scenario: A command that belongs to the shell refuses an address
    Given a second local session exists
    When I ask for "/history" addressed at the other session
    Then it is refused, saying the command is not addressed at a session
    And the command did not run

  Scenario: An id always means the session the command is addressed at
    Given a second local session exists
    And a fact is live in each session, both under id $1
    When I delete "$1" addressed at the other session
    Then the other session's fact is gone
    And the fact in the session I am addressing is untouched

  Scenario: A replayed history entry still reaches the session it originally named
    Given a second local session exists
    When I insert a fact addressed at the other session
    And I replay that same history entry by number
    Then it is answered by the session originally named, not the one now addressed
