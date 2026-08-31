# Acceptance criteria transcribed from docs/user-stories.adoc, US-29 (as amended by task T1,
# docs/tasks/M3/us-29.adoc). "I save {string}" resolves its filename against a scenario-scoped
# temporary directory (ExportAsDrlSteps' own concern), never this project's own source tree,
# so a failing assertion cannot leave a stray file behind in the repository — the one place
# this suite paraphrases "/save rules.drl" rather than reusing the shared "I type" step, for
# that isolation alone; the command actually submitted is still exactly "/save <path>".
Feature: Export the definitions as DRL
  As a rule author I want to write the session's definitions to a .drl file, so that work
  that started as an experiment can go straight into my project.

  Scenario: Save to a file
    Given a type "Person" has already been declared:
      """
      declare Person
          age : int
      end
      """
    And a rule "adult" already exists:
      """
      rule "adult"
      when
          $p : Person(age >= 18)
      then
      end
      """
    When I save "rules.drl"
    Then a valid DRL file is written containing every active definition
    And it is ordered package, imports, globals, declares, functions, queries, rules
    And the shell confirms the path and the number of definitions written
    And the file compiles as a standalone DRL resource

  Scenario: Package declaration, documented default
    Given a type "Person" has already been declared:
      """
      declare Person
          age : int
      end
      """
    When I save "rules.drl"
    Then the file carries the documented default package declaration

  Scenario: Package declaration, overridden by /set package
    Given a type "Person" has already been declared:
      """
      declare Person
          age : int
      end
      """
    And I type "/set package com.acme"
    When I save "rules.drl"
    Then the file carries a package declaration of "com.acme"

  Scenario: Working memory is not persisted
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
      end
      """
    And I type "/insert Person(name = \"TopSecretValue\")"
    When I save "rules.drl"
    Then facts, globals' values and fact handle ids are not written to the file
    And the shell states that only definitions were saved

  Scenario: Save a subset
    Given a type "Person" has already been declared:
      """
      declare Person
          age : int
      end
      """
    And a rule "adult" already exists:
      """
      rule "adult"
      when
          $p : Person(age >= 18)
      then
      end
      """
    When I save "rules.drl" with only snippet 2
    Then only those snippets, plus the imports and types they need, are written

  Scenario: Do not clobber silently
    Given the target file exists
    And a type "Person" has already been declared:
      """
      declare Person
          age : int
      end
      """
    When I save without "--force"
    Then the shell asks for confirmation before overwriting

  Scenario: Unwritable target
    Given a type "Person" has already been declared:
      """
      declare Person
          age : int
      end
      """
    When I save "no-such-dir/rules.drl"
    Then the failure is reported with the path and the reason, and no partial file is left
