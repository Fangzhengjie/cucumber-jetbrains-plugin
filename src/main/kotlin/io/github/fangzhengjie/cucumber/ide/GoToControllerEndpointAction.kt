package io.github.fangzhengjie.cucumber.ide

import com.intellij.codeInsight.hint.HintManager
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.DumbAware
import com.intellij.psi.PsiFile

/**
 * Opens the web controller endpoints called by the feature step at the caret, or by the step
 * definition at the caret in code; several are offered in a chooser.
 */
class GoToControllerEndpointAction : AnAction(), DumbAware {

  override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

  override fun update(event: AnActionEvent) {
    val editor = event.getData(CommonDataKeys.EDITOR)
    val file = event.getData(CommonDataKeys.PSI_FILE)
    event.presentation.isEnabledAndVisible =
        event.project != null &&
            editor != null &&
            file != null &&
            StepAtCaret.mayHaveStep(editor, file)
  }

  override fun actionPerformed(event: AnActionEvent) {
    val project = event.project ?: return
    val editor = event.getData(CommonDataKeys.EDITOR) ?: return
    val file = event.getData(CommonDataKeys.PSI_FILE) ?: return
    val choices = stepReadAction(project, STEP_INDEX_PROGRESS) { choices(editor, file) }
    if (choices == null) {
      HintManager.getInstance()
          .showInformationHint(editor, "No Cucumber step or step definition here")
      return
    }
    EndpointNavigation.show(project, choices, editor, null)
  }

  private fun choices(editor: Editor, file: PsiFile): List<EndpointNavigation.Choice>? {
    val step = StepAtCaret.featureStep(editor, file)
    val targets =
        if (step != null) {
          ControllerEndpointIndex.endpointsCalledBy(step)
        } else {
          val definition =
              StepAtCaret.definition(editor, file, StepUsageIndex.get(file.project)) ?: return null
          ControllerEndpointIndex.endpointsCalledBy(definition)
        }
    return EndpointNavigation.choices(targets)
  }
}
