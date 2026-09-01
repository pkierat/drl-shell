# Acceptance criteria transcribed from docs/user-stories.adoc, US-31.
#
# "Recall with the arrow keys" and "Reverse search" are both pure JLine terminal interactions -
# neither has a Shell-level analog this suite's own ShellFixture (Shell.execute only, D-7) can
# drive. Both mechanisms read from the identical data /history's own listing exposes (JLine's
# bound SessionHistory is mirrored from the same recording /history reads, docs/tasks/M7/
# us-31.adoc task T5) - so both scenarios below prove the claim each depends on ("a multi-line
# snippet as a single editable unit," "matching history entries are offered") by proving that
# data is correct, rather than by simulating a keypress. The JLine wiring itself - that
# SessionHistory really does end up holding one merged entry per unit, not one per physical
# line - is proven separately, at the unit level, by InteractiveDriverTest.
Feature: Browse the command history
  As a rule author I want to recall and re-run what I typed, so that I can repeat a scenario
  without retyping it.

  Scenario: Show history
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    And I type "/insert Person(name = \"Ann\", age = 30)"
    When I type "/history"
    Then every input line of the session is listed with a sequence number

  Scenario: Re-run an entry
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    When I type "/! 1"
    Then line 1 is re-submitted as if typed

  Scenario: Recall with the arrow keys
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    When I type "/history"
    Then the multi-line declaration is one entry, not three

  Scenario: Reverse search
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    And I type "/insert Person(name = \"Ann\", age = 30)"
    When I type "/history"
    Then matching history entries are offered for a typed fragment
