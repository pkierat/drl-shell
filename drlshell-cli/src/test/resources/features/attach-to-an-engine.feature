# US-42: Point the shell at a rule base it does not own.
#
# Added by the post-M19 whole-tree review (finding Y9). US-42 shipped in M18 with no acceptance
# feature at all - it was proved by JUnit tests over per-test Engine doubles, every one of which
# drove $N-shaped commands, which is exactly why the four crashing branches finding Y1 names
# survived the milestone. These scenarios drive the shell the way an author does.
#
# Two deliberate, named substitutions, in the same spirit as tab-completion.feature's own
# (which calls ShellCompleter directly rather than simulating a keypress):
#
#   * "Attach at startup" is exercised through the /connect line that DrlShell's own startup
#     composition builds and runs (applyStartupOptions -> router.execute("/connect ...")).
#     Option parsing itself is DrlShellTest's; what is proved here is what the author sees.
#     That scenario's second half - the prompt naming the target once two sessions are live -
#     is InteractiveDriver.targetLabel's own (T-5, US-55), proved where the prompt is built,
#     exactly as many-sessions.feature's own header already records for the same reason.
#   * No real connector exists in this repository at all (Q-14), so every scenario attaches
#     through the fake one this repository is obliged to ship. Nothing here proves anything
#     about a concrete connector's own behaviour - that is US-44's honest limit.

Feature: Point the shell at a rule base it does not own
  As a rule author, I want to point this shell at a rule engine running in another process,
  so that I can inspect and exercise a live service with the tools I already know.

  Background:
    Given a service holding a fact "Ann"

  Scenario: Attach at startup
    When the shell composes its startup attachment
    Then the attachment is reported, naming the connector, the address and the mode
    And two sessions are live, and the attachment is one of them

  Scenario: Attach in the middle of a session
    Given a local session holding a declared type and a fact
    When I attach to the service
    Then the attachment is reported, naming the connector, the address and the mode
    And the local session is still live, keeps its definitions and its facts, and can still be addressed by name

  Scenario: An attachment can be named when it is made
    When I attach to the service with the alias "api"
    Then commands can be addressed at "api" from then on
    And "api" appears where the sessions are listed

  Scenario: A name that would be ambiguous is refused before anything is attached
    When I attach to the service with the alias "new"
    Then the attachment is refused, naming what is wrong with the alias
    And no connection was opened

  Scenario: A service that cannot promise one user at a time is not attachable
    Given the connector refuses with "the session already has another user"
    When I attach to the service
    Then the attachment is refused, saying why
    And no connection was opened

  Scenario: The mode is chosen when the connection is made
    When I attach to the service in "read-only" mode
    Then the attachment is reported, naming the connector, the address and the mode
    And the reported mode is "read-only"

  Scenario: An attachment that can only be read-only says so before I ask for anything
    Given a connector that offers read-only alone
    When I attach to the service in "read-write" mode
    Then the attachment is refused, saying why

  Scenario: A write against a read-only attachment is refused
    Given the service is read-only
    When I attach to the service in "read-only" mode
    And I type "/delete $1" at the attachment
    Then it is refused for being read-only, naming the mode that would permit it
    And nothing on the service changed

  Scenario: A quiet service is reported, never waited on forever
    Given the service is doing no work at all
    When I attach to the service
    And I type "/facts" at the attachment
    Then the shell reports that the service is idle, within a stated bound

  Scenario: A dropped connection is reported, not swallowed
    Given the service becomes unreachable
    When I attach to the service
    And I type "/facts" at the attachment
    Then the failure is reported as the engine being unreachable
    And no local state claims a change that did not happen

  Scenario: A restarted server invalidates fact ids
    When I attach to the service
    And I type "/facts" at the attachment
    And the service restarts
    And I type "/facts $1" at the attachment
    Then it is reported as belonging to a session that no longer exists, never as a retracted fact
