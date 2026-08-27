# Acceptance criteria transcribed from docs/user-stories.adoc, Epic A.
Feature: Session lifecycle
  As a rule author I want to start a shell that gives me a prompt with an empty rule base
  and empty working memory, so that I can begin experimenting without creating a project.

  Scenario: Cold start
    Given no session is running
    When I launch the shell with no arguments
    Then a banner shows the shell version and the Drools engine version
    And I am told how to get help and how to quit
