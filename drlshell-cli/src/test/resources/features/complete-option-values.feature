# Acceptance criteria for US-64, adapted from its story file under docs/stories/.

Feature: Complete an option's value with Tab

  Scenario: Complete an enumerated value
    When I complete "/connect localhost:8000 --mode r"
    Then "read-only" is among the candidates
    And "read-write" is among the candidates

  Scenario: Complete an operation name
    When I complete "/facts --after="
    Then "fire" is among the candidates
    And "insert" is among the candidates
    And "update" is among the candidates
    And "delete" is among the candidates
    And "set-global" is among the candidates

  Scenario: Complete a connector name
    Given a connector named "fake" is registered
    When I complete "/connect localhost:8000 --connector "
    Then "fake" is among the candidates

  Scenario: Complete an unbounded wait
    When I complete "/facts --wait "
    Then "forever" is among the candidates

  Scenario: Complete a history index
    Given the session holds:
      """
      declare Person
          name : String
      end
      """
    When I complete "/history --rerun "
    Then "1" is among the candidates

  Scenario: A value nothing can enumerate offers nothing
    When I complete "/session new --alias "
    Then no candidates are offered

  Scenario: The two values that already complete are unaffected
    Given the session holds:
      """
      declare Person
          name : String
      end
      """
    And the session holds:
      """
      rule "validate"
          agenda-group "validate"
      when
          $p : Person()
      then
      end
      """
    When I complete "/fire --agenda-group val"
    Then "validate" is among the candidates
