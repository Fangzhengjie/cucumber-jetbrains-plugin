package io.github.fangzhengjie.cucumber.ide

import com.intellij.codeInsight.navigation.actions.GotoDeclarationHandler
import com.intellij.openapi.editor.impl.DocumentMarkupModel
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiManager
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import io.github.fangzhengjie.cucumber.feature.FeatureStep

/**
 * Navigation between web controller endpoints and the feature steps calling them, end to end in a
 * light IDE fixture: the gutter markers the editor actually shows, Ctrl+B on an endpoint path and
 * the Go to Controller Endpoint action.
 */
class ControllerNavigationTest : BasePlatformTestCase() {

  private lateinit var controller: VirtualFile
  private lateinit var feature: VirtualFile

  override fun setUp() {
    super.setUp()
    controller =
        myFixture
            .addFileToProject(
                "main/java/demo/UserController.java",
                """
                package demo;

                @RestController
                @RequestMapping("/api/users")
                public class UserController {

                  @GetMapping("/{id}")
                  public String get(@PathVariable Long id) { return "u" + id; }

                  @PostMapping
                  public String create(@RequestBody String body) { return body; }

                  @GetMapping("/search")
                  public String search() { return ""; }

                  @DeleteMapping("/{id}")
                  public void delete(@PathVariable Long id) {}
                }
                """
                    .trimIndent())
            .virtualFile
    myFixture.addFileToProject(
        "test/java/demo/UserSteps.java",
        """
        package demo;

        public class UserSteps {

          @When("I create a user")
          public void create() throws Exception {
            mvc.perform(post("/api/users").content("{}"));
          }

          @When("I fetch user {int}")
          public void fetch(int id) throws Exception {
            mvc.perform(get("/api/users/" + id));
          }

          @When("I send a GET request to {string}")
          public void send(String path) throws Exception {
            mvc.perform(get(path));
          }
        }
        """
            .trimIndent())
    feature =
        myFixture
            .addFileToProject(
                "test/resources/features/users.feature",
                """
                Feature: Users

                  Scenario: create and fetch
                    When I create a user
                    And I fetch user 42

                  Scenario: raw requests
                    When I send a GET request to "/api/users/7"
                    And I send a GET request to "/api/users/search"
                """
                    .trimIndent())
            .virtualFile
  }

  /** `line N: tooltip` of each gutter icon the editor shows for `file` (lines are 1-based). */
  private fun gutters(file: VirtualFile): List<String> {
    myFixture.configureFromExistingVirtualFile(file)
    myFixture.doHighlighting()
    val document = myFixture.editor.document
    return DocumentMarkupModel.forDocument(document, project, true)
        .allHighlighters
        .mapNotNull { highlighter ->
          val tooltip = highlighter.gutterIconRenderer?.tooltipText ?: return@mapNotNull null
          "line " + (document.getLineNumber(highlighter.startOffset) + 1) + ": " + tooltip
        }
        .sorted()
  }

  private fun offsetOf(file: VirtualFile, text: String): Int {
    val offset = PsiManager.getInstance(project).findFile(file)!!.text.indexOf(text)
    assertTrue("'$text' in ${file.name}", offset >= 0)
    return offset
  }

  fun testControllerGutterIconsCountTheStepsCallingEachEndpoint() {
    val gutters = gutters(controller)
    assertEquals(
        listOf(
            "line 10: POST /api/users is called by 1 feature step: users.feature:4  When I create a user",
            "line 13: GET /api/users/search is called by 1 feature step: users.feature:9  " +
                "And I send a GET request to \"/api/users/search\"",
            "line 7: GET /api/users/{id} is called by 3 feature steps (click to choose)"),
        gutters.filter { "is called by" in it })
    assertFalse(
        "no icon on the DELETE endpoint that no step calls: $gutters",
        gutters.any { it.startsWith("line 16:") })
  }

  fun testCtrlBOnAnEndpointPathOpensTheFeatureSteps() {
    val handler =
        GotoDeclarationHandler.EP_NAME.extensionList
            .filterIsInstance<ControllerEndpointGotoDeclarationHandler>()
            .single()
    val psiFile = PsiManager.getInstance(project).findFile(controller)!!

    fun targetsAt(offset: Int): List<String>? =
        handler.getGotoDeclarationTargets(psiFile.findElementAt(offset), offset, null)?.map {
          (it as FeatureStep).text.trim()
        }

    assertEquals(
        listOf(
            "And I fetch user 42",
            "When I send a GET request to \"/api/users/7\"",
            "And I send a GET request to \"/api/users/search\""),
        targetsAt(offsetOf(controller, "\"/{id}\"") + 1))
    assertEquals(
        listOf("And I send a GET request to \"/api/users/search\""),
        targetsAt(offsetOf(controller, "\"/search\"") + 1))
    assertNull(
        "DELETE is called by no step",
        targetsAt(offsetOf(controller, "@DeleteMapping(\"/{id}\")") + "@DeleteMapping(\"".length))
  }

  fun testFeatureGutterIconsGoBackToTheEndpoints() {
    assertEquals(
        listOf(
            "line 4: Calls POST /api/users  (UserController.java:10)",
            "line 5: Calls GET /api/users/{id}  (UserController.java:7)",
            "line 8: Calls GET /api/users/{id}  (UserController.java:7)",
            "line 9: Calls 2 controller endpoints (click to choose)"),
        gutters(feature).filter { "Calls" in it })
  }

  fun testStepDefinitionsKnowTheEndpointsTheirSourceCalls() {
    val byPattern =
        StepIndex.get(project).definitions.associate { definition ->
          definition.info.pattern to
              ControllerEndpointIndex.endpointsCalledBy(definition).map {
                it.endpoint.methods.joinToString(",") + " " + it.endpoint.path
              }
        }
    assertEquals(
        mapOf(
            "I create a user" to listOf("POST /api/users"),
            "I fetch user {int}" to listOf("GET /api/users/{id}"),
            "I send a GET request to {string}" to emptyList()),
        byPattern)
  }

  fun testGoToControllerEndpointActionOpensTheControllerMethod() {
    myFixture.configureFromExistingVirtualFile(feature)
    myFixture.editor.caretModel.moveToOffset(offsetOf(feature, "I create a user"))
    myFixture.performEditorAction("Cucumber.GoToControllerEndpoint")
    val editors = FileEditorManager.getInstance(project)
    assertEquals(controller, editors.selectedFiles.first())
    assertEquals(
        offsetOf(controller, "@PostMapping"), editors.selectedTextEditor!!.caretModel.offset)
  }
}
