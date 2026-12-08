Feature: Java steps
  Scenario: cucumber-jvm Java patterns
    Given the java service is ready
    And the java user "erin" exists
    When the java client sends 7 requests
    Then the java total is 7

  Scenario: cucumber-jvm Java data table
    Given the java departments are stored in the database
      | id | name  | parent |
      | 1  | Root  | 0      |
      | 3  | Store | 1      |
    Then the java department count is 2
