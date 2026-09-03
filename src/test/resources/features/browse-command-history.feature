# Acceptance criteria for US-31, transcribed from its story file under docs/stories/.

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
    And I type:
      """
      /insert Person(name = "Ann", age = 30)
      """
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
    And I type:
      """
      /insert Person(name = "Ann", age = 30)
      """
    When I type "/history"
    Then matching history entries are offered for a typed fragment
