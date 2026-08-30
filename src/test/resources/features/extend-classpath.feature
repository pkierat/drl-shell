# Acceptance criteria transcribed from docs/user-stories.adoc, US-04 (as amended by task T1,
# docs/tasks/M4/us-04.adoc). Two deliberate paraphrases, both for isolation:
#
#   * "the compiled classes directory" / "the JAR" resolve to a scenario-scoped temporary
#     directory into which ExtendClasspathSteps compiles a real class at test time — never
#     ./target/classes, which is already on the test JVM's own classpath and would make every
#     assertion here vacuous (C-17's fix is invisible for a type the parent classloader can
#     already see). The command actually submitted is still exactly "/classpath add <path>".
#   * "types on that path become importable" is proved by naming the type by its
#     fully-qualified name, because `import` itself is US-06 — see US-04's own NOTE.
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
