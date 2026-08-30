# Acceptance criteria transcribed from docs/user-stories.adoc, Epic A. US-03's own scenarios
# add one Given the story's literal Gherkin does not spell out: a classpath entry, reused from
# ExtendClasspathSteps, because "the session classpath is preserved" cannot be tested without
# one (docs/tasks/M4/us-03.adoc, task T5).
Feature: Session lifecycle
  As a rule author I want to start a shell that gives me a prompt with an empty rule base
  and empty working memory, so that I can begin experimenting without creating a project.

  Scenario: Cold start
    Given no session is running
    When I launch the shell with no arguments
    Then a banner shows the shell version and the Drools engine version
    And I am told how to get help and how to quit

  Scenario: Full reset
    Given the session has definitions and facts
    And "com.acme.pricing.Order" is compiled into a directory the shell cannot already see
    And I have added that directory to the session classpath
    When I type "/reset"
    Then all snippets are discarded
    And the KieBase is rebuilt empty
    And working memory is empty
    And the command history and the session classpath are preserved
    And the shell reports "Session reset."

  Scenario: Reset working memory only
    Given the session has definitions and facts
    When I type "/reset --facts"
    Then all facts are retracted and fact handle ids restart at $1
    And every definition remains in force
