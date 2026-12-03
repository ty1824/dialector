package dev.dialector.cst.generator

import com.squareup.kotlinpoet.FileSpec
import dev.dialector.cst.schema.CstSchema
import java.io.File
import java.nio.file.Path

/**
 * Configuration options for CST code generation.
 */
data class CstGeneratorConfig(
    val generateTokenHandles: Boolean = true,
    val generateCategoryHandles: Boolean = true,
    val generateDebugHelpers: Boolean = true,
    val generateBuilderExtensions: Boolean = true,
    val generateNavigators: Boolean = true,
    val generateValidators: Boolean = true,
    val nodeSuffix: String = "Syntax",
    val categorySuffix: String = "Syntax",
    val tokenSuffix: String = "Token",
    val tokenCategorySuffix: String = "Token",
)

/**
 * Represents a single generated Kotlin source file backed by a KotlinPoet [FileSpec].
 */
data class GeneratedSourceFile(
    val fileName: String,
    val packageName: String,
    val content: String,
    val fileSpec: FileSpec? = null,
) {
    /**
     * Writes this file into the target source [directory].
     */
    fun writeTo(directory: File): File {
        val packageDir = if (packageName.isEmpty()) {
            directory
        } else {
            File(directory, packageName.replace('.', File.separatorChar))
        }
        packageDir.mkdirs()
        val file = File(packageDir, fileName)
        file.writeText(content)
        return file
    }

    /**
     * Writes this file into the target source [directory].
     */
    fun writeTo(directory: Path): Path =
        writeTo(directory.toFile()).toPath()
}

/**
 * Result bundle containing all generated files from a [CstSchema].
 */
data class CstGeneratorResult(
    val files: List<GeneratedSourceFile>,
    val schema: CstSchema,
) {
    /**
     * Returns the underlying KotlinPoet [FileSpec]s for all generated files.
     */
    val fileSpecs: List<FileSpec>
        get() = files.mapNotNull { it.fileSpec }

    /**
     * Writes all generated files into the target source [directory].
     */
    fun writeTo(directory: File): List<File> =
        files.map { it.writeTo(directory) }

    /**
     * Writes all generated files into the target source [directory].
     */
    fun writeTo(directory: Path): List<Path> =
        writeTo(directory.toFile()).map { it.toPath() }

    /**
     * Returns the combined code string of all generated files.
     */
    fun getCombinedSource(): String =
        files.joinToString("\n\n// ==========================================\n\n") {
            "// File: ${it.fileName}\n${it.content}"
        }
}

/**
 * Generator that transforms a [CstSchema] into high-performance, flat-tree Kotlin code
 * with value-class handles and context-parameter getters using [CstKotlinPoetGenerator].
 */
class CstCodeGenerator(
    val config: CstGeneratorConfig = CstGeneratorConfig(),
) {
    private val poetGenerator = CstKotlinPoetGenerator(config)

    /**
     * Generates Kotlin source files from the provided [schema] via KotlinPoet [FileSpec]s.
     */
    fun generate(schema: CstSchema): CstGeneratorResult {
        val specs = poetGenerator.generateFileSpecs(schema)
        val files = specs.map { spec ->
            val sb = StringBuilder()
            spec.writeTo(sb)
            GeneratedSourceFile(
                fileName = "${spec.name}.kt",
                packageName = spec.packageName,
                content = sb.toString(),
                fileSpec = spec,
            )
        }
        return CstGeneratorResult(files = files, schema = schema)
    }

    /**
     * Directly returns the generated KotlinPoet [FileSpec]s for [schema].
     */
    fun generateFileSpecs(schema: CstSchema): List<FileSpec> =
        poetGenerator.generateFileSpecs(schema)
}
