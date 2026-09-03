# Acceptance criteria for US-11a, transcribed from its story file under docs/stories/.

Feature: Configure the shell
  As a rule author I want shell preferences kept separate from rule-base state, so that I can
  tell what /reset will destroy and what it will not.

  Scenario: List settings
    When I type "/set"
    Then every shell setting is listed with its current value and its default

  Scenario: Change a setting
    When I type "/set table.max-width 120"
    Then the setting takes effect immediately and is confirmed

  Scenario: Settings survive a reset, globals do not
    Given a shell setting has been changed and a global has been assigned
    When I type "/reset"
    Then the setting keeps its value
    And the global is gone with the rest of the rule base

  Scenario: Reject an unknown setting
    When I name a setting that does not exist
    Then an error lists the settings that do
