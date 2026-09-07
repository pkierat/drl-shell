# Acceptance criteria for US-03 and US-50, transcribed from their story files under docs/stories/.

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

  # US-50: /reset with a classpath entry that has vanished from disk since it was added.

  Scenario: Reset with a classpath entry that no longer exists
    Given the session has definitions and facts
    And "com.acme.pricing.Order" is compiled into a directory the shell cannot already see
    And I have added that directory to the session classpath
    And that directory is deleted from disk
    When I type "/reset"
    Then the entry is dropped from the session classpath
    And the drop is reported, naming the entry and why it was dropped
    And all snippets are discarded
    And the KieBase is rebuilt empty
    And working memory is empty

  Scenario: The entries that still exist are kept
    Given the session has definitions and facts
    And "com.acme.pricing.Order" is compiled into a directory the shell cannot already see
    And I have added that directory to the session classpath
    And a second, empty directory is also on the session classpath
    And that directory is deleted from disk
    When I type "/reset"
    Then the surviving entry is still on the session classpath afterward
    And the dropped entry is no longer listed

  Scenario: Nothing is reported when every entry is still there
    Given the session has definitions and facts
    And "com.acme.pricing.Order" is compiled into a directory the shell cannot already see
    And I have added that directory to the session classpath
    When I type "/reset"
    Then the shell reports "Session reset."

  Scenario: Every entry has vanished
    Given the session has definitions and facts
    And "com.acme.pricing.Order" is compiled into a directory the shell cannot already see
    And I have added that directory to the session classpath
    And a second, empty directory is also on the session classpath
    And that directory is deleted from disk
    And the second directory is deleted from disk
    When I type "/reset"
    Then every entry is dropped and named
    And the reset still completes

  Scenario: Only a full reset is affected
    Given the session has definitions and facts
    And "com.acme.pricing.Order" is compiled into a directory the shell cannot already see
    And I have added that directory to the session classpath
    And that directory is deleted from disk
    When I type "/reset --facts"
    Then all facts are retracted and fact handle ids restart at $1
    And the session classpath still lists the vanished entry, untouched
