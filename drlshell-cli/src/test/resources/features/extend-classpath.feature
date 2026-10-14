# Acceptance criteria for US-04, US-50 and US-52, transcribed from their story files
# under docs/stories/.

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

  Scenario: A class compiled for a newer Java than the shell runs on
    Given the session has definitions and facts
    And "com.acme.pricing.Order" is compiled for a newer Java than the shell runs on
    And I have added that directory to the session classpath
    When I submit a definition that names "com.acme.pricing.Order"
    Then the definition is rejected with a message naming the class, the Java it was compiled for and the Java the shell runs on
    And the session is still usable: working memory is intact and the next snippet still builds

  # US-52: taking one entry back. Not the opposite of an add - the session classloader is
  # append-only within a rule-base generation (C-18, D-11), so a removal replaces the generation.

  Scenario: Remove an entry nothing depends on
    Given the session has definitions and facts
    And "com.acme.pricing.Order" is compiled into a directory the shell cannot already see
    And I have added that directory to the session classpath
    And a second, empty directory is also on the session classpath
    When I remove the second directory from the session classpath with --force
    Then the second directory is gone from the session classpath
    And every definition is still active, with its snippet id and its verbatim text unchanged
    And the removal is confirmed, reporting what it cost

  Scenario: Removing an entry a definition depends on
    Given the session has definitions and facts
    And "com.acme.pricing.Order" is compiled into a directory the shell cannot already see
    And I have added that directory to the session classpath
    And a rule references a type only that directory provides
    When I remove that directory from the session classpath with --force
    Then the shell refuses, naming the dependent definition and its snippet id
    And that directory is still on the session classpath
    And the session is still usable: working memory is intact and the next snippet still builds

  Scenario: Live facts are named before they are lost
    Given the session has definitions and facts
    And a second, empty directory is also on the session classpath
    When I remove the second directory from the session classpath
    Then the shell reports which facts will be retracted, with their values
    And nothing has been removed while the question is still open

  Scenario: Cancelling changes nothing
    Given the session has definitions and facts
    And a second, empty directory is also on the session classpath
    And a removal of the second directory is awaiting confirmation
    When I type "/cancel"
    Then the second directory is still on the session classpath
    And the facts that would have been retracted are still in working memory

  Scenario: An assigned global value does not survive the rebuild
    Given a second, empty directory is also on the session classpath
    And a global has been declared and assigned a value
    When I remove the second directory from the session classpath with --force
    Then the global is still declared
    And the removal reports that its assigned value was lost

  Scenario: Removing an entry that is not on the classpath
    When I remove a path that is not on the session classpath
    Then an error names the path that is not on the classpath
    And the session classpath is unchanged

