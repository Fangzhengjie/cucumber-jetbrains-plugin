package io.github.fangzhengjie.cucumber.feature

import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.codeInspection.ProblemHighlightType
import com.intellij.codeInspection.ProblemsHolder
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiElementVisitor
import io.github.fangzhengjie.cucumber.core.ExpressionProblems
import io.github.fangzhengjie.cucumber.ide.CreateStepDefinitionFix
import io.github.fangzhengjie.cucumber.ide.StepIndex

class FeatureStepInspection : LocalInspectionTool() {

  override fun buildVisitor(holder: ProblemsHolder, isOnTheFly: Boolean): PsiElementVisitor =
      object : PsiElementVisitor() {
        override fun visitElement(element: PsiElement) {
          val step = element as? FeatureStep ?: return
          val index: StepIndex.Index = StepIndex.get(step.project)
          val matches = index.matching(step)
          if (matches.isEmpty()) {
            val keyword = step.effectiveKeyword()
            val text = FeatureOutlines.matchText(step)
            val candidates = index.definitions.map { it.info }.filter { it.acceptsKeyword(keyword) }
            val invalid =
                candidates.firstOrNull { it.expressionProblem != null && it.matchesAsRegex(text) }
            val mismatch =
                io.github.fangzhengjie.cucumber.core.StepArguments.bestMismatch(candidates, text)
            val message =
                when {
                  invalid != null ->
                      "Undefined Cucumber step: step definition '${invalid.pattern}' is read as a " +
                          "Cucumber Expression, which is invalid: ${invalid.expressionProblem} " +
                          ExpressionProblems.regexHint(invalid.language)
                  mismatch != null -> "Undefined Cucumber step: " + mismatch.message
                  else -> "Undefined Cucumber step"
                }
            if (index.files.any { entry -> entry.file.isWritable }) {
              holder.registerProblem(
                  step,
                  message,
                  ProblemHighlightType.GENERIC_ERROR_OR_WARNING,
                  CreateStepDefinitionFix())
            } else {
              holder.registerProblem(step, message, ProblemHighlightType.GENERIC_ERROR_OR_WARNING)
            }
          } else if (matches.any { it.info.expressionProblem != null }) {
            val invalid = matches.first { it.info.expressionProblem != null }.info
            holder.registerProblem(
                step,
                "Step definition '${invalid.pattern}' is not a valid Cucumber Expression: " +
                    "${invalid.expressionProblem} Cucumber fails to start with it.",
                ProblemHighlightType.GENERIC_ERROR_OR_WARNING)
          } else if (matches.size > 1) {
            holder.registerProblem(
                step,
                "Ambiguous Cucumber step (" + matches.size + " definitions)",
                ProblemHighlightType.GENERIC_ERROR_OR_WARNING)
          }
        }
      }
}
