# Acceptance criteria for US-57, transcribed from its story file under docs/stories/.

Feature: Ask before every write to an engine I do not own
  As a rule author with a shell attached to somebody else's running engine, I want every command
  that writes to that engine to go through the same standing question /delete and /update already
  ask, so that what protects me is what the command does, not which commands a story named.

  Background:
    Given a service I am attached to

  Scenario: Inserting into an attached session asks first
    When I insert a fact
    Then I am asked to confirm, and the question names the value
    And nothing has been inserted until I answer

  Scenario: Answering yes inserts exactly what the question named
    When I insert a fact
    And I answer the question with "yes"
    Then the fact is in the service's working memory

  Scenario: Firing an attached session asks first
    When I fire the rules
    Then I am asked to confirm, and the question says the effect cannot be previewed
    And nothing has fired until I answer

  Scenario: Assigning a global on an attached session asks first
    Given the service declares a global "tax"
    When I assign "0.2" to the global "tax"
    Then I am asked to confirm, and the question names the global and the value
    And the global still holds its previous value

  Scenario: A read-only command never asks
    When I run "/facts" against the attachment
    Then nothing is asked

  Scenario: --force answers yes without asking
    When I insert a fact with "--force"
    Then the write happens without a question
    And the fact is in the service's working memory

  Scenario: --ask=none runs every write without asking
    Given the confirmation policy is "none"
    When I insert a fact
    Then the write happens without a question

  Scenario: A local session is unchanged under the default policy
    Given I switch to the local session and declare a type
    When I insert a fact
    Then the write happens without a question

  Scenario: The gate is the primitive, not the command name
    When I run every command that declares one of the engine's write primitives
    Then each one of them asked before it changed anything
