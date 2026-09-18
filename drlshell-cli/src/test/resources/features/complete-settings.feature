# Acceptance criteria for US-65, adapted from its story file under docs/stories/.

Feature: Complete a setting's name and value with Tab

  Scenario: Complete a setting name
    When I complete "/set "
    Then "ask" is among the candidates
    And "wait" is among the candidates

  Scenario: Complete a partially typed setting name
    When I complete "/set fire."
    Then "fire.stack-trace" is among the candidates

  Scenario: Complete an enumerated setting's value
    When I complete "/set ask "
    Then "none" is among the candidates
    And "local" is among the candidates
    And "remote" is among the candidates
    And "all" is among the candidates

  Scenario: Complete a boolean setting's value
    When I complete "/set fire.stack-trace "
    Then "true" is among the candidates
    And "false" is among the candidates

  Scenario: Complete an unbounded wait
    When I complete "/set wait "
    Then "forever" is among the candidates

  Scenario: A free-form setting offers no value
    When I complete "/set table.max-width "
    Then no candidates are offered
