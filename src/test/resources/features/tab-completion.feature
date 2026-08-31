# Acceptance criteria transcribed from docs/user-stories.adoc, US-33.
#
# Every "When I press Tab..." step below calls ShellCompleter.complete(...) directly rather than
# simulating a keypress — the same substitution US-31's own browse-command-history.feature
# already made for its two JLine-terminal-only scenarios, and for the identical reason: a dumb,
# streams-backed Terminal reads an escape sequence as literal characters, not a key event
# (docs/tasks/M7/us-31.adoc's own <<m-ergonomics>>).
#
# "Pending work is visible" (the story's sixth scenario) has no scenario here at all — it is
# InteractiveDriver's own prompt string, which Shell.execute never returns and this suite's own
# ShellFixture (Shell.execute only, D-7) therefore cannot observe. InteractiveDriverTest is this
# scenario's acceptance proof instead, the same substitution US-34's own persistence scenarios
# already made for the identical structural reason (docs/tasks/M7/us-33.adoc task T6).
Feature: Complete names with Tab
  As a rule author I want Tab completion, so that I do not have to remember exact names or
  command spellings.

  Scenario: Complete a command
    When I press Tab after typing "/fi"
    Then "/fire" is offered
    And "/facts" is not offered

  Scenario: Complete a type name
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    When I press Tab after typing "/insert Pers"
    Then "Person" is offered

  Scenario: Complete a field name
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    When I press Tab after typing "/insert Person("
    Then "name = " is offered
    And "age = " is offered

  Scenario: Complete a definition name
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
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
    When I press Tab after typing "/rules adu"
    Then "adult" is offered

  Scenario: Complete an agenda group name (US-22)
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    And a rule "validate" already exists:
      """
      rule "validate"
          agenda-group "validate"
      when
          $p : Person(age >= 18)
      then
      end
      """
    When I press Tab after typing "/fire --agenda-group val"
    Then "validate" is offered

  Scenario: Complete a path
    Given a file "scenario.dsh" exists in the completion sandbox directory
    When I press Tab after typing "/open <dir>/scen"
    Then a path ending with "scenario.dsh" is offered

  Scenario: Completion never blocks
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    And I type "/insert Person(name = \"Ann\", age = 30)"
    When I press Tab after typing "/insert Pers"
    Then the completion call returns promptly
    And the session is unchanged by completion
