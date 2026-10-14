# Acceptance criteria for US-30, transcribed from its story file under docs/stories/.

Feature: Load definitions from a file
  As a rule author I want to pull definitions in from a file, so that I can start from my
  project's existing rules instead of retyping them.

  Scenario: Load a DRL file
    Given a file "rules.drl" containing:
      """
      declare Person
          age : int
      end

      rule "adult"
      when
          $p : Person(age >= 18)
      then
      end
      """
    When I open "rules.drl"
    Then each definition becomes a snippet, as if I had typed it
    And a summary reports how many definitions were loaded

  Scenario: Load a file with shell commands and DRL snippets mixed
    Given a type "Person" has already been declared:
      """
      declare Person
          age : int
      end
      """
    And a file "setup.dsh" containing:
      """
      /insert Person(age = 30)
      rule "adult"
      when
          $p : Person(age >= 18)
      then
      end
      """
    When I open "setup.dsh"
    Then its lines are executed in order, as if typed

  Scenario: A definition in the file fails
    Given a file "rules.drl" containing:
      """
      declare Person
          age : int
      end

      declare Broken
          age : notAType
      end

      rule "adult"
      when
          $p : Person(age >= 18)
      then
      end
      """
    When I open "rules.drl"
    Then the failure is reported with the file name and line number
    And the remaining definitions still load
    And a summary states how many succeeded and how many failed

  Scenario: Existing definitions with the same name are replaced under the redefinition rules
    Given a type "Person" has already been declared:
      """
      declare Person
          age : int
      end
      """
    And a file "rules.drl" containing:
      """
      declare Person
          age  : int
          name : String
      end
      """
    When I open "rules.drl"
    Then the redefinition is reported as replacing the earlier snippet

  Scenario: Working memory is preserved across a load
    Given a type "Person" has already been declared:
      """
      declare Person
          age : int
      end
      """
    And I type "/insert Person(age = 30)"
    And a file "more-rules.drl" containing:
      """
      rule "adult"
      when
          $p : Person(age >= 18)
      then
      end
      """
    When I open "more-rules.drl"
    Then fact "$1" is still present

  Scenario: Missing or unreadable file
    When I open "does-not-exist.drl"
    Then an error names the path and the session is unchanged

  Scenario: A file this shell itself wrote can be read back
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
    And the session is saved to "roundtrip.drl"
    When I open "roundtrip.drl" into a fresh session
    Then every saved definition is present in the fresh session

  Scenario: A file's package makes the classes in that package resolvable
    Given "com.acme.Order" is on the session classpath
    And a file "rules.drl" containing:
      """
      package com.acme;

      import java.util.*;

      rule "big order"
      when
          Order(total > 100)
      then
      end
      """
    When I open "rules.drl"
    Then the rule compiles
    And the package line is installed as the import "com.acme.*"
    And that import is listed, dropped and saved like any other
