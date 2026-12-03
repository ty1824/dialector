package dev.dialector.diagnostic

import dev.dialector.syntax.Node
import dev.dialector.syntax.NodeClassifierPredicate
import dev.dialector.syntax.NodePredicate
import dev.dialector.syntax.given

interface DiagnosticSeverity {
    object Error : DiagnosticSeverity
    object Warning : DiagnosticSeverity
    object Info : DiagnosticSeverity
    object Hint : DiagnosticSeverity
}

interface DiagnosticContext {
    /**
     * Registers a diagnostic for the given node.
     */
    fun diagnostic(message: String, node: Node, severity: DiagnosticSeverity = DiagnosticSeverity.Error)
}

context(context: DiagnosticContext)
fun diagnostic(message: String, node: Node, severity: DiagnosticSeverity = DiagnosticSeverity.Error) {
    context.diagnostic(message, node, severity)
}

/**
 * A rule that produces diagnostics for nodes matching a [NodePredicate]
 */
interface DiagnosticRule<T : Node, C> {
    val isValidFor: NodePredicate<T, C>
    val diagnostics: context(DiagnosticContext) C.(node: T) -> Unit

    operator fun invoke(node: Node, context: C, diagnosticContext: DiagnosticContext) {
        @Suppress("UNCHECKED_CAST")
        if (isValidFor(node, context)) diagnostics(diagnosticContext, context, node as T)
    }
}

/**
 * Produces a [DiagnosticRule] from the given [NodePredicate] and checking function.
 *
 * @param T The node type being checked.
 * @param C The [DiagnosticContext] type
 */
infix fun <T : Node, C> NodePredicate<T, C>.check(
    check: context(DiagnosticContext) C.(node: T) -> Unit,
): DiagnosticRule<T, C> =
    object : DiagnosticRule<T, C> {
        override val isValidFor: NodePredicate<T, C> = this@check
        override val diagnostics: context(DiagnosticContext) C.(node: T) -> Unit = check
    }
