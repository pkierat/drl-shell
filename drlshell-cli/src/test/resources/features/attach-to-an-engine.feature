# Acceptance criteria for US-42, transcribed from its story file under docs/stories/.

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
