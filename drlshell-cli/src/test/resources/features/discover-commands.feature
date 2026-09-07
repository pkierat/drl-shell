# Acceptance criteria for US-05, transcribed from its story file under docs/stories/.

Feature: Discover the available commands
  As a rule author I want built-in help, so that I can learn the command set without leaving
  the terminal.

  Scenario: Command overview
    When I type "/help"
    Then all commands are listed, grouped by topic, each with a one-line summary

  Scenario: Help for one command
    When I type "/help insert"
    Then the full syntax of /insert is shown with at least one example

  Scenario: Unknown command
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    And I type:
      """
      /insert Person(name = "Ann", age = 30)
      """
    When I type "/nonsense"
    Then an error states that the command is unknown
    And up to three similarly-spelled commands are suggested
    And the session is otherwise unaffected

  Scenario: --quiet does not suppress the unknown command error
    When I type "/nonsense"
    Then the unknown command error is still shown with --quiet
