package io.github.fangzhengjie.cucumber.ide

import com.intellij.codeInsight.hint.HintManager
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.ui.SimpleListCellRenderer
import com.intellij.ui.awt.RelativePoint
import javax.swing.JList

/** Opens the controller endpoints a step calls; several are offered in a chooser. */
object EndpointNavigation {

  /** A chosen endpoint, described while still in a read action. */
  class Choice(val target: ControllerEndpointIndex.Target, val description: String)

  /** Read action: [Choice]s for `targets`, sorted by file and offset. */
  fun choices(targets: List<ControllerEndpointIndex.Target>): List<Choice> =
      targets
          .sortedWith(compareBy({ it.file.viewProvider.virtualFile.path }, { it.endpoint.offset }))
          .map { Choice(it, it.describe()) }

  fun navigate(project: Project, target: ControllerEndpointIndex.Target) {
    val file = target.file.viewProvider.virtualFile
    if (file.isValid) {
      OpenFileDescriptor(project, file, target.endpoint.offset).navigate(true)
    }
  }

  /**
   * Opens a single endpoint directly; several are offered in a chooser at `where` or the editor
   * caret. None shows a hint in `editor`.
   */
  fun show(project: Project, choices: List<Choice>, editor: Editor?, where: RelativePoint?) {
    if (choices.isEmpty()) {
      if (editor != null) {
        HintManager.getInstance().showInformationHint(editor, "No controller endpoint called here")
      }
      return
    }
    if (choices.size == 1) {
      navigate(project, choices[0].target)
      return
    }
    val popup =
        JBPopupFactory.getInstance()
            .createPopupChooserBuilder(choices)
            .setTitle("Controller Endpoints Called")
            .setRenderer(
                object : SimpleListCellRenderer<Choice>() {
                  override fun customize(
                      list: JList<out Choice>,
                      value: Choice?,
                      index: Int,
                      selected: Boolean,
                      hasFocus: Boolean,
                  ) {
                    text = value?.description ?: ""
                  }
                })
            .setNamerForFiltering { it.description }
            .setItemChosenCallback { navigate(project, it.target) }
            .createPopup()
    when {
      where != null -> popup.show(where)
      editor != null -> popup.showInBestPositionFor(editor)
      else -> popup.showCenteredInCurrentWindow(project)
    }
  }
}
