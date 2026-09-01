# Acceptance criteria transcribed from docs/user-stories.adoc, US-11b (as amended by
# docs/tasks/M7/us-11b.adoc, which found the story needed no amendment: its own NOTE already
# named /facts, /delete and /update's target as the constraint-slot commands, and /insert and
# /update's value as the value-slot ones).
#
# "Both operators in one command" is US-19's own worked example, reused verbatim here rather
# than re-derived, since this story's own scenario names it as its own regression proof: neither
# slot's guard may fire on the other's correctly-used operator.
#
# "The shell never guesses" is a whole-document invariant, not a single input - proven here as
# one closing scenario across /insert, /delete and /update rather than as three near-duplicate
# ones, since duplicating it three times would prove the same thing three times over.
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
    When I type "/delete Person(name = \"Ann\")"
    Then a located error states that = assigns and == matches
    And it names /delete's argument as a constraint pattern
    And nothing is deleted

  Scenario: Value slot given a comparison
    When I type "/insert Person(name == \"Ann\")"
    Then a located error states that a value position takes =
    And nothing is inserted

  Scenario: Both operators in one command
    Given I type "/insert Person(name = \"Ann\", age = 30)"
    When I type "/update Person(name == \"Ann\") Person(name = \"Ann\", age = 31)"
    Then both are accepted, each in its own position

  Scenario: The shell never guesses
    Then no command reads = as == or == as =, with or without a warning
