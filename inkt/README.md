# inkt

An incremental query framework for Kotlin, inspired by [Salsa](https://github.com/salsa-rs/salsa).

`inkt` lets you express computations as composable queries whose results are memoized and automatically recomputed only when their dependencies actually change.

This is particularly useful in processes that reuse a large set of common values, or long-lived processes that perform complex, layered computations based on gradually-changing datasets. Compilers and language servers are a premier example of these, which is why Inkt was built to support Dialector.

## Installation

Add `inkt` to your `build.gradle.kts` (requires JVM 17+):

```kotlin
repositories {
    mavenCentral()
}

dependencies {
    implementation("dev.dialector:inkt:<latest version>")
}
```

## Quick Start

```kotlin
val text by defineQuery<String, String>()
val wordCount by defineQuery<String, Int> { file ->
    query(text, file).split(" ").size
}

val db = QueryDatabaseImpl()
db.writeTransaction {
    set(text, "notes.txt", "hello incremental world")
    println(query(wordCount, "notes.txt")) // computes: 3
    println(query(wordCount, "notes.txt")) // cached: 3
}
```

See [ShorthandExample.kt](src/main/kotlin/dev/dialector/inkt/example/ShorthandExample.kt) for a fuller example.

## Query Definitions

Queries are defined with the `defineQuery` property delegate:

- **Input queries** omit an implementation (e.g., `val text by defineQuery<String, String>()`). Their values are supplied externally via `set(...)`; querying an unset key throws `NotImplementedError`.
- **Derived queries** provide a computation block that can call `query(...)` on other queries. Results are cached and backdated when recomputation produces an equal value, avoiding unnecessary downstream work.
- **Explicit overrides:** Any derived query can also be explicitly assigned a value with `set(...)` and later reverted to its derived behavior with `remove(...)`.

### Guidelines & Constraints

- **Purity & determinism:** Query implementations must not mutate the database or rely on external mutable state—results should depend only on the key and other queries.
- **Equality:** Keys (`K`) and return values (`V`) should implement value-based `equals`/`hashCode`, as they are used for cache lookup and change detection (backdating).
- **Exceptions & error handling:** Expected failures should be modeled in the query's return type (e.g., nullable types, `Result`, or sealed error types) rather than thrown and caught across `query(...)` calls. Uncaught exceptions propagate safely without corrupting database state, but catching an exception thrown by a nested `query(...)` call is not tracked for incremental invalidation.
- **Cycles:** Cyclic query dependencies are detected at runtime and throw an `IllegalStateException`.
