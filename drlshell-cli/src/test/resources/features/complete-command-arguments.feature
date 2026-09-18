# Acceptance criteria for US-66, adapted from its story file under docs/stories/.

Feature: Complete a command's arguments with Tab

  Scenario: Complete a command name for help
    When I complete "/help fi"
    Then "fire" is among the candidates

  Scenario: Complete a snippet id to edit
    Given the session holds:
      """
      declare Person
          name : String
      end
      """
    When I complete "/edit "
    Then "1" is among the candidates

  Scenario: Complete a kind to list
    When I complete "/list "
    Then "types" is among the candidates
    And "type" is not among the candidates

  Scenario: Complete a snippet id to save
    Given the session holds:
      """
      declare Person
          name : String
      end
      """
    When I complete "/save out.drl "
    Then "1" is among the candidates

  Scenario: Complete a history index
    Given the session holds:
      """
      declare Person
          name : String
      end
      """
    When I complete "/! "
    Then "1" is among the candidates

  Scenario: Complete an assignable global
    Given the session holds:
      """
      global String audit
      """
    When I complete "/global au"
    Then "audit" is among the candidates

  Scenario: A position nothing can enumerate offers nothing
    When I complete "/eval "
    Then no candidates are offered
