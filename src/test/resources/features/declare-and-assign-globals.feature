# Acceptance criteria transcribed from docs/user-stories.adoc, US-11.
#
# "Unassigned global at fire time" also proves the milestone plan's own <<unassigned>> finding
# (docs/tasks/M5/milestone-a-complete-rule-language.adoc): the failed activation is consumed, so
# assigning the global afterwards and firing again does not silently report 0 without saying why.
Feature: Declare and assign globals
  As a rule author I want to declare globals and give them values from the shell, so that I can
  exercise rules that collect results or call out to a collaborator.

  Scenario: Declare a global
    When I type "global java.util.List auditLog"
    Then the global is registered on the KieBase and confirmed
    And its value is null until assigned

  Scenario: Assign a global
    Given a global "java.util.List auditLog" has already been declared
    When I type "/global auditLog = new java.util.ArrayList()"
    Then the expression is evaluated and set on the session
    And the assignment is confirmed with the value's own rendering

  Scenario: Inspect globals
    Given a global "java.util.List auditLog" has already been declared
    And I type "/global auditLog = new java.util.ArrayList()"
    When I type "/globals"
    Then every declared global is listed with its type and current value

  Scenario: Observe a mutation made by a rule
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
      end
      """
    And a global "java.util.List auditLog" has already been declared
    And a rule "audit" already exists:
      """
      rule "audit"
      when
          $p : Person()
      then
          auditLog.add($p);
      end
      """
    And I type "/global auditLog = new java.util.ArrayList()"
    And I type "/insert Person(name = \"Ann\")"
    When the rule fires and I inspect the global again
    Then the added element is visible

  Scenario: Unassigned global at fire time
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
      end
      """
    And a global "java.util.List auditLog" has already been declared
    And a rule "audit" already exists:
      """
      rule "audit"
      when
          $p : Person()
      then
          auditLog.add($p);
      end
      """
    And I type "/insert Person(name = \"Ann\")"
    When I type "/fire"
    Then the failure is reported as a rule-execution error naming the global
    And the session remains usable
    And the failure states that the activation is lost and the fact must be re-matched

  # Found characterizing this story's own hazard table (docs/tasks/M5/
  # milestone-a-complete-rule-language.adoc's own <<globals-hazards>>), not predicted by it: a
  # constraint that calls a method on an unassigned global throws a type distinct from a
  # consequence's own exception (ConstraintEvaluationException, not ConsequenceException), and an
  # early implementation let it escape /fire uncaught rather than reporting it the same way.
  Scenario: Unassigned global dereferenced in a constraint
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
      end
      """
    And a global "java.util.List auditLog" has already been declared
    And a rule "sizeCheck" already exists:
      """
      rule "sizeCheck"
      when
          $p : Person(name != null, name.length() == auditLog.size())
      then
      end
      """
    And I type "/insert Person(name = \"A\")"
    When I type "/fire"
    Then the failure is reported as a rule-execution error naming the global
    And the session remains usable
