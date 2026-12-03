package dev.dialector.syntax

interface RootId

/**
 * An abstract syntactic representation of a program.
 */
interface SyntacticModel {
    fun getRoots(): Sequence<Node>
    fun getRoot(id: RootId): Node?
}
