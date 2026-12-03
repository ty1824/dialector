package dev.dialector.semantic

import dev.dialector.syntax.Node
import dev.dialector.syntax.NodeReference
import dev.dialector.util.DataGraph

sealed class ScopeGraphNode
class ScopeNode(val scope: ScopeVariable) : ScopeGraphNode()
class ReferenceNode(val reference: NodeReference<*>) : ScopeGraphNode()
class ElementNode(val node: Node) : ScopeGraphNode()

sealed class ScopeGraphEdge

class Declaring(val name: String, val namespace: Namespace?) : ScopeGraphEdge()
class Inheriting(val label: String) : ScopeGraphEdge()
class Referencing(val namespace: Namespace?) : ScopeGraphEdge()
class ReferencingType(val namespace: Namespace, val target: NodeReference<out Node>) : ScopeGraphEdge()

class ScopeGraph {
    private val graph: DataGraph<ScopeGraphNode, ScopeGraphEdge> = DataGraph()
    private val scopeNodes: MutableMap<ScopeVariable, ScopeNode> = mutableMapOf()
    private val elementNodes: MutableMap<Node, ElementNode> = mutableMapOf()
    private val referenceNodes: MutableMap<NodeReference<*>, ReferenceNode> = mutableMapOf()

    private fun ScopeVariable.scopeNode(): ScopeNode = scopeNodes.computeIfAbsent(this, ::ScopeNode)
    private fun Node.elementNode(): ElementNode = elementNodes.computeIfAbsent(this, ::ElementNode)
    private fun NodeReference<*>.referenceNode(): ReferenceNode = referenceNodes.computeIfAbsent(this, ::ReferenceNode)

    fun inherit(scope: ScopeVariable, inheritFrom: ScopeVariable, label: String) {
        graph.addEdge(Inheriting(label), scope.scopeNode(), inheritFrom.scopeNode())
    }

    fun declare(scope: ScopeVariable, element: Node, name: String, namespace: Namespace?) {
        graph.addEdge(Declaring(name, namespace), scope.scopeNode(), element.elementNode())
    }

    fun reference(reference: NodeReference<*>, scope: ScopeVariable, namespace: Namespace?) {
        graph.addEdge(Referencing(namespace), reference.referenceNode(), scope.scopeNode())
    }

    fun getDeclarations(scope: ScopeVariable, namespace: Namespace? = null): Sequence<Pair<String, Node>> {
        val scopeNode = graph.getNode(scope.scopeNode())
        return if (scopeNode == null) {
            sequenceOf()
        } else {
            scopeNode.getEdgesOfType<Declaring>().filter {
                namespace == null || it.data.namespace == namespace
            }.map { it.data.name to (it.target.data as ElementNode).node }
        }
    }

    fun getAllDeclarations(scope: ScopeVariable, namespace: Namespace? = null): Sequence<Pair<String, Node>> = sequence {
        val immediateDeclarations = getDeclarations(scope, namespace)
        yieldAll(immediateDeclarations)

        graph.getNode(scope.scopeNode())?.getEdgesOfType<Inheriting>()?.forEach {
            yieldAll(getAllDeclarations((it.target.data as ScopeNode).scope, namespace))
        }
    }

    fun getTargetNode(reference: NodeReference<*>): Node? {
        val refNode = graph.getNode(reference.referenceNode())
        return if (refNode == null) {
            null
        } else {
            val referencingEdge = refNode.getEdgesOfType<Referencing>().first()
            getAllDeclarations((referencingEdge.target.data as ScopeNode).scope, referencingEdge.data.namespace)
                .first { (name, element) -> reference.targetIdentifier == name }
                .second
        }
    }

    inline fun <reified T : Node> getTarget(reference: NodeReference<T>): T? =
        getTargetNode(reference) as? T
}
