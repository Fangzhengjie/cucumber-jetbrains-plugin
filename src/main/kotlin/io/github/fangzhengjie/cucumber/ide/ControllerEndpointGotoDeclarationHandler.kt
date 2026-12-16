package io.github.fangzhengjie.cucumber.ide

import com.intellij.codeInsight.navigation.actions.GotoDeclarationHandler
import com.intellij.openapi.editor.Editor
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import io.github.fangzhengjie.cucumber.core.LiteralRanges

/**
 * Ctrl+click / Ctrl+B on a web controller endpoint's path literal (e.g. `@GetMapping("/{id}")`)
 * opens the feature steps calling it; several give a chooser. Endpoints without a path literal are
 * left alone, so Ctrl+B on the annotation still opens its declaration.
 */
class ControllerEndpointGotoDeclarationHandler : GotoDeclarationHandler {

  override fun getGotoDeclarationTargets(
      sourceElement: PsiElement?,
      offset: Int,
      editor: Editor?,
  ): Array<PsiElement>? {
    val file = sourceElement?.containingFile ?: return null
    val endpoint = ControllerEndpointIndex.endpointAt(file, offset) ?: return null
    val text = file.viewProvider.contents
    if (endpoint.offset >= text.length || text[endpoint.offset] == '@') {
      return null
    }
    // A coarse leaf (plain text / TextMate) would make Ctrl+hover underline all of it.
    val leafRange = sourceElement.textRange
    if (sourceElement.parent is PsiFile &&
        LiteralRanges.leafIsCoarser(
            leafRange.startOffset, leafRange.endOffset, endpoint.offset, endpoint.end)) {
      return null
    }
    val usages = ControllerEndpointIndex.get(file.project).of(endpoint)
    val targets = StepUsageIndex.featureStepTargets(file.project, usages)
    return if (targets.isEmpty()) null else targets
  }
}
