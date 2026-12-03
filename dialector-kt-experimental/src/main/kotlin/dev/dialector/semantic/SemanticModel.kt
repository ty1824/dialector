package dev.dialector.semantic

import dev.dialector.semantic.type.Type
import dev.dialector.semantic.type.lattice.TypeLattice
import dev.dialector.syntax.Node
import dev.dialector.syntax.NodeReference
import dev.dialector.syntax.SyntacticModel

interface Scope

/**
 * Maintains semantic information relating to a [SyntacticModel]
 */
interface SemanticModel {
    val typeLattice: TypeLattice

    fun typeOf(node: Node): Type?

    fun scopeFor(node: Node): Scope?

    fun resolve(reference: NodeReference<*>): Node?
}
