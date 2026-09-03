# Acceptance criteria for US-11b, transcribed from its story file under docs/stories/.

Feature: Distinguish assignment from comparison
  As a rule author I want the shell to tell me when I have written = for == or the reverse, so
  that it never quietly does the opposite of what I asked.

  Background:
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """

  Scenario: Constraint slot given an assignment
    When I type:
      """
      /delete Person(name = "Ann")
      """
    Then a located error states that = assigns and == matches
    And it names /delete's argument as a constraint pattern
    And nothing is deleted

  Scenario: Value slot given a comparison
    When I type:
      """
      /insert Person(name == "Ann")
      """
    Then a located error states that a value position takes =
    And nothing is inserted

  Scenario: Both operators in one command
    Given I type:
      """
      /insert Person(name = "Ann", age = 30)
      """
    When I type:
      """
      /update Person(name == "Ann") Person(name = "Ann", age = 31)
      """
    Then both are accepted, each in its own position

  Scenario: The shell never guesses
    Then no command reads = as == or == as =, with or without a warning
