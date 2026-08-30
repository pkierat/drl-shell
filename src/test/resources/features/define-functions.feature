# Acceptance criteria transcribed verbatim from docs/user-stories.adoc, US-09, as amended
# 2026-08-30 (see that file's own NOTE beside the split "Redefine a function" scenario).
#
# The abstract "I enter a complete DRL function declaration" and "I define a function whose
# name already exists" steps carry a concrete docstring, the same shape
# DeclareFactTypesSteps' own "I enter a complete {string} block:" already established for
# US-07 — the story's own wording names the *shape* of the input, the docstring supplies it.
Feature: Define functions
  As a rule author I want to define DRL functions, so that I can factor logic out of
  constraints and consequences.

  Scenario: Define a function
    When I enter a complete DRL function declaration:
      """
      function int twice(int n) {
          return n * 2;
      }
      """
    Then it is compiled and confirmed with its signature
    And it is callable from rules, queries and other functions

  Scenario: Redefine a function
    Given a function named "twice" already exists:
      """
      function int twice(int n) {
          return n * 2;
      }
      """
    When I define a function whose name already exists:
      """
      function int twice(int n) {
          return n * 100;
      }
      """
    Then the new definition replaces the old one
    And a fact matched for the first time after the redefinition uses the new behaviour

  Scenario: A redefined function does not retroactively re-fire
    Given a fact has already been matched and fired over by a rule that calls a function
    When I redefine that function:
      """
      function int twice(int n) {
          return n * 100;
      }
      """
    Then the next /fire does not re-run that rule for that fact
    And only a fact matched for the first time afterwards sees the new behaviour

  Scenario: Call a function directly
    Given a function named "discount" already exists:
      """
      function double discount(double amount, double rate) {
          return amount * (1 - rate);
      }
      """
    When I type "/eval discount(100, 0.2)"
    Then the expression is evaluated in the session context and its value is printed
    And the session is not modified

  Scenario: A bare expression is not evaluated
    When I type "2 + 2" with no command prefix
    Then an error states that bare input must be a DRL definition
    And it suggests "/eval 2 + 2"
    And nothing is evaluated
