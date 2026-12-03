package dev.dialector.inkt

import dev.dialector.inkt.next.QueryDatabaseImpl
import dev.dialector.inkt.next.QueryDefinition
import dev.dialector.inkt.next.defineQuery
import dev.dialector.inkt.next.query
import dev.dialector.inkt.next.remove
import dev.dialector.inkt.next.set
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import kotlin.test.BeforeTest
import kotlin.test.assertEquals
import kotlin.test.assertFails

class InvocationCounter {
    private var counter = 0
    fun increment() {
        counter++
    }

    fun checkAndReset(): Int {
        val ret = counter
        counter = 0
        return ret
    }

    fun reset() {
        counter = 0
    }
}

class DatabaseTest {
    private val someInput by defineQuery<Int>("daInput")
    private val otherInput by defineQuery<Int>()
    private val timesTwoCounter = InvocationCounter()
    private val someInputTimesTwo by defineQuery<Int>("derived2") {
        timesTwoCounter.increment()
        query(someInput) * 2
    }
    private val doubleArgument by defineQuery<Int, Int> { it + it }

    private var transitiveInvokeCount = InvocationCounter()
    private val transitive by defineQuery<String, Int> { arg ->
        transitiveInvokeCount.increment()
        val doubledSomeInput = query(doubleArgument, query(someInput))
        doubledSomeInput + arg.length
    }

    private val otherTransitiveCounter = InvocationCounter()
    private val otherTransitive by defineQuery<Int> {
        otherTransitiveCounter.increment()
        query(someInputTimesTwo) + query(otherInput)
    }

    private lateinit var database: QueryDatabaseImpl

    @BeforeTest
    fun init() {
        database = QueryDatabaseImpl()
        timesTwoCounter.reset()
        transitiveInvokeCount.reset()
        otherTransitiveCounter.reset()
    }

    @Test
    fun basicExecution() {
        // Run each query twice to ensure consistency
        database.set(someInput, 5)
        assertEquals(5, database.query(someInput))
        assertEquals(5, database.query(someInput))
        assertEquals(10, database.query(someInputTimesTwo))
        assertEquals(10, database.query(someInputTimesTwo))
        assertEquals(12, database.query(transitive, "hi"))
        assertEquals(12, database.query(transitive, "hi"))
        assertEquals(13, database.query(transitive, "hi!"))

        // Verify that the `transitive` query was only invoked twice, once for each unique argument
        assertEquals(2, transitiveInvokeCount.checkAndReset())

        // Change someInput and repeat
        database.set(someInput, 100)
        assertEquals(100, database.query(someInput))
        assertEquals(100, database.query(someInput))
        assertEquals(200, database.query(someInputTimesTwo))
        assertEquals(200, database.query(someInputTimesTwo))
        assertEquals(202, database.query(transitive, "hi"))
        assertEquals(202, database.query(transitive, "hi"))
        assertEquals(203, database.query(transitive, "hi!"))
        assertEquals(2, transitiveInvokeCount.checkAndReset())

        // All calls should fail after removing dependency
        database.remove(someInput)
        assertFails { database.query(someInput) }
        assertFails { database.query(someInputTimesTwo) }
        assertFails { database.query(transitive, "hi") }
        assertFails { database.query(transitive, "hi!") }
    }

    @Test
    fun `caching and invalidation of queries upon change`() {
        database.writeTransaction {
            set(someInput, 5)
            set(otherInput, 100)
            query(otherTransitive) // Should run fully here
            set(otherInput, 100)
            query(otherTransitive) // Should not recompute, setting to the same value
            set(someInput, 6)
            query(otherTransitive) // Should recompute fully
            set(otherInput, 5)
            query(otherTransitive) // Should not re-run times two
            set(someInputTimesTwo, 12)
            query(otherTransitive) // Should not recompute, derived query was explicitly assigned the same value
            remove(someInputTimesTwo)
            query(otherTransitive) // Should recompute fully
            set(someInput, 5)
            set(someInput, 6)
            query(otherTransitive) // Should only recompute intermediate value, result should be the same.
        }

        assertEquals(4, timesTwoCounter.checkAndReset())
        assertEquals(4, otherTransitiveCounter.checkAndReset())
    }

    @Test
    fun implementationWithExplicitValue() {
        assertEquals(4, database.query(doubleArgument, 2))
        assertEquals(6, database.query(doubleArgument, 3))

        // 2 + 2 = 5
        database.set(doubleArgument, 2, 5)
        assertEquals(5, database.query(doubleArgument, 2))
        // Result for 3 should be unchanged
        assertEquals(6, database.query(doubleArgument, 3))

        // 2 + 2 = 4, whew
        database.remove(doubleArgument, 2)
        assertEquals(4, database.query(doubleArgument, 2))
        assertEquals(6, database.query(doubleArgument, 3))
    }

    @Test
    fun `stale result after removing explicit override on derived query`() {
        database.set(someInput, 10) // rev 1: someInput.changedAt = 1
        database.set(otherInput, 1) // rev 2: otherInput.changedAt = 2
        database.set(someInputTimesTwo, 999) // rev 3: override derived query

        // Evaluates at rev 3 (verifiedAt = 3, changedAt = 3)
        assertEquals(1000, database.query(otherTransitive))

        // Remove override at rev 4
        database.remove(someInputTimesTwo)

        // Re-evaluate intermediate query directly: recomputes 20 at rev 4
        assertEquals(20, database.query(someInputTimesTwo))

        // Downstream query sees someInputTimesTwo.changedAt (4) > otherTransitive.verifiedAt (3) and recomputes
        assertEquals(21, database.query(otherTransitive))
    }

    @Test
    fun `backdating works for null query results`() {
        val nullableCounter = InvocationCounter()
        val nullableDerived by defineQuery<Int?>("nullableDerived") {
            nullableCounter.increment()
            val input = query(someInput)
            if (input > 0) null else input
        }
        val downstreamCounter = InvocationCounter()
        val downstream by defineQuery<Int>("nullableDownstream") {
            downstreamCounter.increment()
            query(nullableDerived) ?: -1
        }

        database.set(someInput, 1)
        assertEquals(-1, database.query(downstream))
        assertEquals(1, nullableCounter.checkAndReset())
        assertEquals(1, downstreamCounter.checkAndReset())

        // Change input so nullableDerived recomputes, but still produces null
        database.set(someInput, 2)
        assertEquals(null, database.query(nullableDerived))
        assertEquals(1, nullableCounter.checkAndReset())

        // Downstream should not recompute because null was backdated to the original revision
        assertEquals(-1, database.query(downstream))
        assertEquals(0, nullableCounter.checkAndReset())
        assertEquals(0, downstreamCounter.checkAndReset())
    }

    @Test
    fun `verification does not leak transitive dependencies into active query frame`() {
        val isPositive by defineQuery<Boolean>("isPositive") {
            query(someInputTimesTwo) > 0
        }
        val dependentCounter = InvocationCounter()
        val dependent by defineQuery<Int>("dependent") {
            dependentCounter.increment()
            if (query(isPositive)) 1 else 0
        }

        // Rev 1: cache someInputTimesTwo (10) and isPositive (true); dependent is not cached yet
        database.set(someInput, 5)
        assertEquals(true, database.query(isPositive))

        // Rev 2: change input so verifying isPositive during dependent's execution re-runs someInputTimesTwo
        database.set(someInput, 10)
        assertEquals(1, database.query(dependent))
        assertEquals(1, dependentCounter.checkAndReset())

        // Rev 3: change input again; someInputTimesTwo changes (20 -> 40) but isPositive still returns true.
        // If someInputTimesTwo leaked into dependent's dependencies, dependent would recompute here.
        database.set(someInput, 20)
        assertEquals(1, database.query(dependent))
        assertEquals(0, dependentCounter.checkAndReset())
    }

    @Test
    fun `backdating during verification preserves changedAt for other dependents`() {
        val isPositiveCounter = InvocationCounter()
        val isPositive by defineQuery<Boolean>("isPositive") {
            isPositiveCounter.increment()
            query(someInput) > 0
        }
        val dependentACounter = InvocationCounter()
        val dependentA by defineQuery<Int>("dependentA") {
            dependentACounter.increment()
            if (query(isPositive)) 1 else 0
        }
        val dependentBCounter = InvocationCounter()
        val dependentB by defineQuery<Int>("dependentB") {
            dependentBCounter.increment()
            if (query(isPositive)) 10 else 20
        }

        // Rev 1: evaluate both dependents
        database.set(someInput, 5)
        assertEquals(1, database.query(dependentA))
        assertEquals(10, database.query(dependentB))
        assertEquals(1, isPositiveCounter.checkAndReset())
        assertEquals(1, dependentACounter.checkAndReset())
        assertEquals(1, dependentBCounter.checkAndReset())

        // Rev 2: input changes, but isPositive still evaluates to true
        database.set(someInput, 10)

        // Verifying dependentA re-executes isPositive and should backdate its changedAt to rev 1
        assertEquals(1, database.query(dependentA))
        assertEquals(1, isPositiveCounter.checkAndReset())
        assertEquals(0, dependentACounter.checkAndReset())

        // Verifying dependentB should see isPositive's backdated changedAt (1 <= 1) and skip recomputation
        assertEquals(10, database.query(dependentB))
        assertEquals(0, isPositiveCounter.checkAndReset())
        assertEquals(0, dependentBCounter.checkAndReset())
    }

    @Test
    fun `stale result when dependency changed in an earlier revision then backdated on re-verification`() {
        val isPositive by defineQuery<Boolean>("isPositive") {
            query(someInput) > 0
        }
        val dependent by defineQuery<Int>("dependent") {
            if (query(isPositive)) 1 else 0
        }

        // Rev 1: isPositive = true (changedAt = 1), dependent = 1 (verifiedAt = 1)
        database.set(someInput, 5)
        assertEquals(1, database.query(dependent))

        // Rev 2: isPositive changes to false (changedAt = 2, verifiedAt = 2); dependent is NOT queried
        database.set(someInput, -5)
        assertEquals(false, database.query(isPositive))

        // Rev 3: someInput changes again, isPositive still evaluates to false (backdated to changedAt = 2)
        database.set(someInput, -10)

        // dependent (verifiedAt = 1) must recompute because isPositive changed at rev 2 (> 1)
        assertEquals(0, database.query(dependent))
    }

    @Test
    fun `transaction context cannot be used after transaction ends or from another thread`() {
        database.set(someInput, 5)

        val escapedRead = database.readTransaction { this }
        assertFails { escapedRead.query(someInput) }

        val escapedWrite = database.writeTransaction { this }
        assertFails { escapedWrite.query(someInput) }
        assertFails { escapedWrite.set(someInput, 10) }
        assertFails { escapedWrite.remove(someInput) }

        database.writeTransaction {
            var threadFailure: Throwable? = null
            val thread = Thread {
                try {
                    query(someInput)
                } catch (e: Throwable) {
                    threadFailure = e
                }
            }
            thread.start()
            thread.join()
            assertEquals(IllegalStateException::class, threadFailure?.let { it::class })
        }
    }

    @Test
    fun `mutating database during query execution throws`() {
        val mutatingQuery by defineQuery<Int>("mutatingQuery") {
            database.set(someInput, 42)
            query(someInput)
        }

        assertFails { database.query(mutatingQuery) }
    }

    val cyclicQuery: QueryDefinition<Int, Int> by defineQuery { arg ->
        arg + query(cyclicQuery, arg)
    }
    val possiblyCyclic: QueryDefinition<Int, Int> by defineQuery { arg ->
        if (arg < 2 && arg % 2 == 1) {
            arg
        } else {
            query(possiblyCyclic, arg % 2)
        }
    }

    @Test
    fun cyclicQueryDetection() {
        assertFails { database.query(cyclicQuery, 2) }

        assertEquals(1, database.query(possiblyCyclic, 1))
        assertEquals(1, database.query(possiblyCyclic, 3))
        assertEquals(1, database.query(possiblyCyclic, 5))
        assertFails { database.query(possiblyCyclic, 2) }
        assertFails { database.query(possiblyCyclic, 4) }
        assertFails { database.query(possiblyCyclic, 8) }
    }

    @Test
    fun `print database`() {
        database.writeTransaction {
            set(someInput, 5)
            set(otherInput, 10)
            query(otherTransitive)
            set(someInput, 100)
        }

        val expected = """
            |=========================
            |Current revision = 3
            |Query store: QueryDefinition(daInput)
            |  kotlin.Unit to InputValue(value=100, changedAt=3)
            |Query store: QueryDefinition(otherInput)
            |  kotlin.Unit to InputValue(value=10, changedAt=2)
            |Query store: QueryDefinition(derived2)
            |  kotlin.Unit to DerivedValue(value=10, dependencies=[(daInput, kotlin.Unit)], verifiedAt=2, changedAt=2)
            |Query store: QueryDefinition(otherTransitive)
            |  kotlin.Unit to DerivedValue(value=20, dependencies=[(derived2, kotlin.Unit), (otherInput, kotlin.Unit)], verifiedAt=2, changedAt=2)
            |=========================
            |
        """.trimMargin()

        val os = ByteArrayOutputStream(1024)
        val originalOut = System.out
        try {
            System.setOut(PrintStream(os))
            database.print()
            assertEquals(expected, os.toString())
        } finally {
            System.setOut(originalOut)
        }
    }
}
