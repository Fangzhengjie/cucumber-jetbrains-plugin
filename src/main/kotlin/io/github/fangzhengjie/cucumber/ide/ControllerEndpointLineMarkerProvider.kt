package io.github.fangzhengjie.cucumber.ide

import com.intellij.codeInsight.daemon.LineMarkerInfo
import com.intellij.codeInsight.daemon.LineMarkerProviderDescriptor
import com.intellij.openapi.editor.markup.GutterIconRenderer
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import com.intellij.ui.awt.RelativePoint
import io.github.fangzhengjie.cucumber.CucumberIcons
import io.github.fangzhengjie.cucumber.core.ControllerEndpoints
import java.awt.event.MouseEvent
import javax.swing.Icon

/**
 * Gutter icon on each web controller endpoint (`@GetMapping("/users/{id}")`, `@GET @Path(...)`,
 * NestJS `@Get(':id')`, ...) that feature steps call; the tooltip gives the count, a click opens
 * the step (or chooses among several). Endpoints no feature step calls get no icon. See
 * [ControllerEndpointIndex].
 */
class ControllerEndpointLineMarkerProvider : LineMarkerProviderDescriptor() {

  override fun getName(): String = "Cucumber feature steps calling an endpoint"

  override fun getIcon(): Icon = CucumberIcons.CUCUMBER

  override fun getLineMarkerInfo(element: PsiElement): LineMarkerInfo<*>? = null

  override fun collectSlowLineMarkers(
      elements: MutableList<out PsiElement>,
      result: MutableCollection<in LineMarkerInfo<*>>,
  ) {
    val first = elements.firstOrNull() ?: return
    val file = first.containingFile ?: return
    val endpoints = ControllerEndpointIndex.endpointsIn(file)
    if (endpoints.isEmpty()) {
      return
    }
    val references = ControllerEndpointIndex.get(file.project)
    for (element in elements) {
      if (element.firstChild != null || element.containingFile != file) {
        continue
      }
      val range = element.textRange ?: continue
      for (endpoint in endpoints) {
        if (endpoint.offset < range.startOffset || endpoint.offset >= range.endOffset) {
          continue
        }
        ProgressManager.checkCanceled()
        val usages = references.of(endpoint)
        if (usages.isNotEmpty()) {
          result.add(marker(element, endpoint, range, usages))
        }
      }
    }
  }

  private fun marker(
      element: PsiElement,
      endpoint: ControllerEndpoints.Endpoint,
      leafRange: TextRange,
      usages: List<StepUsageIndex.Usage>,
  ): LineMarkerInfo<PsiElement> {
    val offset = endpoint.offset
    val count = usages.size
    val name = (endpoint.methods.joinToString(",").ifEmpty { "*" }) + " " + endpoint.path
    val tooltip =
        if (count == 1) "$name is called by 1 feature step: " + usages[0].describe()
        else "$name is called by $count feature steps (click to choose)"
    return LineMarkerInfo(
        element,
        TextRange(offset, minOf(offset + 1, leafRange.endOffset)),
        CucumberIcons.CUCUMBER,
        { tooltip },
        { mouseEvent: MouseEvent, target: PsiElement ->
          val project = target.project
          val current =
              stepReadAction(project, STEP_INDEX_PROGRESS) {
                val file = target.containingFile
                val now =
                    if (file == null) null
                    else
                        ControllerEndpointIndex.endpointsIn(file).firstOrNull {
                          it.offset == offset
                        }
                if (now == null) emptyList() else ControllerEndpointIndex.get(project).of(now)
              } ?: return@LineMarkerInfo
          StepUsagesPopup.show(
              project,
              current,
              "Feature Steps Calling This Endpoint",
              null,
              RelativePoint(mouseEvent))
        },
        GutterIconRenderer.Alignment.RIGHT,
        { "Feature steps calling this endpoint" })
  }
}
