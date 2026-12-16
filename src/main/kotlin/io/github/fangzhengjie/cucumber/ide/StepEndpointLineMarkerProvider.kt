package io.github.fangzhengjie.cucumber.ide

import com.intellij.codeInsight.daemon.LineMarkerInfo
import com.intellij.codeInsight.daemon.LineMarkerProviderDescriptor
import com.intellij.icons.AllIcons
import com.intellij.openapi.editor.markup.GutterIconRenderer
import com.intellij.openapi.progress.ProgressManager
import com.intellij.psi.PsiElement
import com.intellij.ui.awt.RelativePoint
import io.github.fangzhengjie.cucumber.feature.FeatureStep
import io.github.fangzhengjie.cucumber.feature.FeatureTokenTypes
import java.awt.event.MouseEvent
import javax.swing.Icon

/**
 * Gutter icon on each feature step that calls web controller endpoints (by its text or its step
 * definitions' source, see [ControllerEndpointIndex]); click it to open the controller method, or
 * choose among several. The reverse of [ControllerEndpointLineMarkerProvider].
 */
class StepEndpointLineMarkerProvider : LineMarkerProviderDescriptor() {

  override fun getName(): String = "Cucumber controller endpoints a step calls"

  override fun getIcon(): Icon = AllIcons.Gutter.Web

  override fun getLineMarkerInfo(element: PsiElement): LineMarkerInfo<*>? = null

  override fun collectSlowLineMarkers(
      elements: MutableList<out PsiElement>,
      result: MutableCollection<in LineMarkerInfo<*>>,
  ) {
    for (element in elements) {
      if (element.node?.elementType != FeatureTokenTypes.STEP_KEYWORD) {
        continue
      }
      val step = element.parent as? FeatureStep ?: continue
      ProgressManager.checkCanceled()
      val targets = ControllerEndpointIndex.endpointsCalledBy(step)
      if (targets.isEmpty()) {
        continue
      }
      val tooltip =
          if (targets.size == 1) "Calls " + targets[0].describe()
          else "Calls ${targets.size} controller endpoints (click to choose)"
      result.add(
          LineMarkerInfo(
              element,
              element.textRange,
              AllIcons.Gutter.Web,
              { tooltip },
              { mouseEvent: MouseEvent, keyword: PsiElement ->
                val project = keyword.project
                val choices =
                    stepReadAction(project, STEP_INDEX_PROGRESS) {
                      val current = keyword.parent as? FeatureStep
                      if (current == null || !current.isValid) emptyList()
                      else
                          EndpointNavigation.choices(
                              ControllerEndpointIndex.endpointsCalledBy(current))
                    } ?: return@LineMarkerInfo
                EndpointNavigation.show(project, choices, null, RelativePoint(mouseEvent))
              },
              GutterIconRenderer.Alignment.RIGHT,
              { "Go to controller endpoint" }))
    }
  }
}
