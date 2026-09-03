# Acceptance criteria for US-04, transcribed from its story file under docs/stories/.

Feature: Extend the session classpath
  As a rule author I want to add my project's classes and JARs to the session, so that I can
  write rules against my real domain model instead of retyping it as declare blocks.

  Scenario: Add a directory of compiled classes
    Given "com.acme.pricing.Order" is compiled into a directory the shell cannot already see
    When I add that directory to the session classpath
    Then the entry is appended to the session classpath
    And the entry is confirmed with its resolved absolute path
    And types on that path become importable

  Scenario: Add a JAR after definitions already exist
    Given the session has definitions and facts
    And "com.acme.pricing.Order" is packaged into a JAR the shell cannot already see
    When I add that JAR to the session classpath
    Then the existing snippets are rebuilt against the new classpath before it is accepted
    And working memory is preserved
    And the entry is appended only because every existing snippet still compiles

  Scenario: Reject an entry that breaks existing definitions
    Given the session has definitions and facts
    And a rival "shell.Person" is compiled into a directory the shell cannot already see
    When I add that directory to the session classpath
    Then every snippet that no longer compiles is named, with its id and the reason
    And the entry is not added and the session classpath is unchanged
    And the session is still usable: working memory is intact and the next snippet still builds
    And the shell says that starting a fresh session is the way to take the entry anyway

  Scenario: Reject a missing entry
    When I add a path that does not exist to the session classpath
    Then an error names the path
    And the session classpath is unchanged

  Scenario: Show the classpath
    Given "com.acme.pricing.Order" is compiled into a directory the shell cannot already see
    And I have added that directory to the session classpath
    When I type "/classpath"
    Then every entry is listed in resolution order
