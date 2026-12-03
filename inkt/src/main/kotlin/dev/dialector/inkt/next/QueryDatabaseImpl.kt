package dev.dialector.inkt.next

internal data class QueryKey<K : Any, V>(val queryDef: QueryDefinition<K, V>, val key: K) {
    override fun toString(): String =
        "(${queryDef.name}, $key)"
}

internal sealed interface Value<V> {
    var value: V
    var changedAt: Int
}

internal data class InputValue<V>(override var value: V, override var changedAt: Int) : Value<V>

internal data class DerivedValue<V>(
    override var value: V,
    var dependencies: List<QueryKey<*, *>>,
    var verifiedAt: Int,
    override var changedAt: Int,
) : Value<V>

internal class QueryFrame<K : Any>(
    val queryKey: QueryKey<K, *>,
    val dependencies: MutableSet<QueryKey<*, *>> = linkedSetOf(),
)

internal interface QueryExecutionContext : QueryContext {
    fun pushFrame(key: QueryKey<*, *>)
    fun popFrame(): QueryFrame<*>

    /**
     * Adds a dependency to the current frame.
     */
    fun addDependency(key: QueryKey<*, *>)
}

internal inline fun <T> QueryExecutionContext.withFrame(key: QueryKey<*, *>, block: () -> T): Pair<T, QueryFrame<*>> {
    pushFrame(key)
    lateinit var frame: QueryFrame<*>
    val result = try {
        block()
    } finally {
        frame = popFrame()
    }
    return result to frame
}

class QueryDatabaseImpl : QueryDatabase {
    private val storage: MutableMap<QueryDefinition<*, *>, MutableMap<*, out Value<*>>> = mutableMapOf()
    private var currentRevision = 0

    private val lock = Any()

    override fun <T> readTransaction(body: QueryContext.() -> T): T {
        synchronized(lock) {
            val ownerThread = Thread.currentThread()
            var active = true
            fun checkValid() {
                check(active) { "Cannot use QueryContext after its transaction has ended." }
                check(Thread.currentThread() == ownerThread) {
                    "Transaction must be used only on the thread that started it."
                }
            }
            return try {
                object : QueryContext {
                    override fun <K : Any, V> query(definition: QueryDefinition<K, V>, key: K): V {
                        checkValid()
                        return this@QueryDatabaseImpl.query(definition, key)
                    }
                }.body()
            } finally {
                active = false
            }
        }
    }

    override fun <T> writeTransaction(body: DatabaseContext.() -> T): T {
        synchronized(lock) {
            val ownerThread = Thread.currentThread()
            var active = true
            fun checkValid() {
                check(active) { "Cannot use DatabaseContext after its transaction has ended." }
                check(Thread.currentThread() == ownerThread) {
                    "Transaction must be used only on the thread that started it."
                }
            }
            return try {
                object : DatabaseContext {
                    override fun <K : Any, V> query(definition: QueryDefinition<K, V>, key: K): V {
                        checkValid()
                        return this@QueryDatabaseImpl.query(definition, key)
                    }

                    override fun <K : Any, V> set(definition: QueryDefinition<K, V>, key: K, value: V) {
                        checkValid()
                        this@QueryDatabaseImpl.set(definition, key, value)
                    }

                    override fun <K : Any, V> remove(definition: QueryDefinition<K, V>, key: K) {
                        checkValid()
                        this@QueryDatabaseImpl.remove(definition, key)
                    }
                }.body()
            } finally {
                active = false
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun <K : Any, V> getQueryStorage(query: QueryDefinition<K, V>): MutableMap<K, Value<V>> =
        storage.computeIfAbsent(query) { mutableMapOf<K, Value<V>>() } as MutableMap<K, Value<V>>

    @Suppress("UNCHECKED_CAST")
    private fun <K : Any, V> getQueryStorageOrNull(query: QueryDefinition<K, V>): MutableMap<K, Value<V>>? =
        storage[query] as MutableMap<K, Value<V>>?

    private fun <K : Any, V> get(queryKey: QueryKey<K, V>): Value<V>? =
        getQueryStorageOrNull(queryKey.queryDef)?.get(queryKey.key)

    private fun nextRevision(): Int {
        check(currentRevision < Int.MAX_VALUE) { "Database revision overflow." }
        return ++currentRevision
    }

    private fun <K : Any, V> set(inputDef: QueryDefinition<K, V>, key: K, value: V) {
        val queryStorage = getQueryStorage(inputDef)
        when (val currentValue = queryStorage[key]) {
            null -> queryStorage[key] = InputValue(value, nextRevision())
            is InputValue -> {
                // Only register a change if the value actually has changed
                if (currentValue.value != value) {
                    currentValue.value = value
                    currentValue.changedAt = nextRevision()
                }
            }
            else -> {
                // If the new input value is equivalent to the existing value, backdate it.
                val revision = if (currentValue.value != value) {
                    nextRevision()
                } else {
                    currentValue.changedAt
                }
                queryStorage[key] = InputValue(value, revision)
            }
        }
    }

    private fun <K : Any, V> remove(inputDef: QueryDefinition<K, V>, key: K) {
        if (getQueryStorageOrNull(inputDef)?.remove(key) != null) {
            nextRevision()
        }
    }

    /**
     * Obtains a value for a given query def and key
     */
    private fun <K : Any, V> query(queryDef: QueryDefinition<K, V>, key: K): V =
        fetch(QueryExecutionContextImpl(this), queryDef, key)

    /**
     * Obtains a value for a given query def and key using an existing QueryExecutionContext
     */
    private fun <K : Any, V> fetch(context: QueryExecutionContext, queryDef: QueryDefinition<K, V>, key: K): V {
        val queryKey = QueryKey(queryDef, key)

        val result = when (val existingValue = getQueryStorageOrNull(queryDef)?.get(key)) {
            is InputValue<V> -> existingValue.value

            is DerivedValue<V> -> {
                if (verify(context, existingValue)) {
                    existingValue.value
                } else {
                    execute(context, queryKey, existingValue)
                }
            }

            null -> execute(context, queryKey)
        }

        context.addDependency(queryKey)
        return result
    }

    private fun <K : Any, V> execute(
        context: QueryExecutionContext,
        queryKey: QueryKey<K, V>,
        storage: DerivedValue<V>? = null,
    ): V {
        val queryRevision = currentRevision
        val (definition, key) = queryKey
        val (value, frame) = context.withFrame(queryKey) {
            definition.execute(context, key)
        }
        // Sanity check - a query must not modify the database
        check(queryRevision == currentRevision) { "Database revision was modified during query execution." }

        val queryStorage = getQueryStorage(definition)
        val changedAt = if (storage != null && storage.value == value) {
            // If the new value is equivalent to the previous value, backdate to the previous value's changedAt
            storage.changedAt
        } else {
            queryRevision
        }
        queryStorage[key] = DerivedValue(value, frame.dependencies.toList(), queryRevision, changedAt)

        return value
    }

    /**
     * Checks whether a derived value is up-to-date based on its dependencies.
     *
     * Returns true if the value is considered up-to-date, false if it must be recomputed.
     */
    private fun verify(context: QueryExecutionContext, value: DerivedValue<*>): Boolean {
        // Short-circuit if possible
        if (value.verifiedAt == currentRevision) {
            return true
        }

        val noDepsChanged = value.dependencies.none { dep ->
            // If the dependency exists, check if it may have changed.
            // If it does not exist, it has "changed" (likely removed) and thus must be recomputed.
            maybeChangedAfter(context, dep, value.verifiedAt)
        }

        return if (noDepsChanged) {
            value.verifiedAt = currentRevision
            true
        } else {
            false
        }
    }

    /**
     * Checks if a value may have changed as of the given revision.
     */
    private fun <K : Any, V> maybeChangedAfter(
        context: QueryExecutionContext,
        key: QueryKey<K, V>,
        asOfRevision: Int,
    ): Boolean {
        val value = get(key) ?: return true

        // If this dependency already changed after asOfRevision, the caller is definitely stale.
        if (value.changedAt > asOfRevision) {
            return true
        }

        // If the value is not derived (is an input) or is a verified derived value, it hasn't changed.
        if (value !is DerivedValue<V> || verify(context, value)) {
            return false
        }

        // If the value is not verified, re-run and check if it produces the same result.
        val newValue = execute(context, key, value)
        return value.value != newValue
    }

    fun print() {
        synchronized(lock) {
            println("=========================")
            println("Current revision = $currentRevision")
            storage.forEach { (query, store) ->
                println("Query store: $query")
                store.forEach { (key, value) ->
                    println("  $key to $value")
                }
            }
            println("=========================")
        }
    }

    internal class QueryExecutionContextImpl(private val database: QueryDatabaseImpl) : QueryExecutionContext {
        private val queryStack: MutableList<QueryFrame<*>> = mutableListOf()

        override fun <K : Any, V> query(definition: QueryDefinition<K, V>, key: K): V = database.fetch(this, definition, key)

        private fun checkCanceled() {}

        override fun pushFrame(key: QueryKey<*, *>) {
            checkCanceled()
            if (queryStack.any { it.queryKey == key }) {
                throw IllegalStateException(
                    "Cycle detected: $key already in ${queryStack.joinToString { it.queryKey.toString() }}",
                )
            }
            queryStack.add(QueryFrame(key))
        }

        override fun popFrame(): QueryFrame<*> = queryStack.removeLast()

        override fun addDependency(key: QueryKey<*, *>) {
            queryStack.lastOrNull()?.let { frame ->
                frame.dependencies += key
            }
        }
    }
}
