package dev.hsbrysk.kuery.spring.r2dbc.internal

import io.r2dbc.spi.Readable
import io.r2dbc.spi.Row
import io.r2dbc.spi.RowMetadata
import java.util.concurrent.ConcurrentHashMap
import java.util.function.Function

/**
 * Makes a row mapper remember, for the rows of one result, which types the driver cannot decode a
 * column to.
 *
 * The mappers ask the driver for the target type first and fall back to the raw value and the
 * ConversionService when it fails. The driver reports the failure with an exception, so a column that
 * needs the fallback (an enum, a type read by a converter, ...) would pay for one on every row. With
 * this wrapper, the first row still asks the driver, so a codec registered in the driver keeps its
 * priority, and the following rows go straight to the fallback.
 *
 * Call this once per fetch: the returned function is stateful, unlike the cached mapper it wraps.
 */
internal fun <T : Any> Function<Readable, T>.rememberingRejectedTypes(): Function<Readable, T> {
    val delegate = this
    return object : Function<Readable, T> {
        // A statement can produce several results, whose columns differ. Drivers share one metadata
        // instance between the rows of a result, so its identity tells the results apart. A lost
        // update between threads only costs another failed attempt.
        @Volatile
        private var current: RejectedTypes? = null

        override fun apply(readable: Readable): T {
            if (readable !is Row) {
                return delegate.apply(readable)
            }
            val metadata = readable.metadata
            val rejectedTypes = current?.takeIf { it.metadata === metadata }
                ?: RejectedTypes(metadata).also { current = it }
            return delegate.apply(RejectionTrackingRow(readable, rejectedTypes))
        }
    }
}

/** Whether the driver already failed to decode the column to [type] for an earlier row of the result. */
internal fun Readable.isKnownToReject(
    index: Int,
    type: Class<*>,
): Boolean = this is RejectionTrackingRow && rejectedTypes.contains(index, type)

private class RejectedTypes(val metadata: RowMetadata) {
    private val types = ConcurrentHashMap.newKeySet<Pair<Int, Class<*>>>()

    fun add(
        index: Int,
        type: Class<*>,
    ) {
        types.add(index to type)
    }

    fun contains(
        index: Int,
        type: Class<*>,
    ): Boolean = types.isNotEmpty() && (index to type) in types
}

// Delegates explicitly instead of with `by`, which skips the default methods of Java interfaces.
private class RejectionTrackingRow(
    private val delegate: Row,
    val rejectedTypes: RejectedTypes,
) : Row {
    override fun getMetadata(): RowMetadata = delegate.metadata

    override fun get(index: Int): Any? = delegate.get(index)

    override fun get(name: String): Any? = delegate.get(name)

    override fun <T : Any> get(
        name: String,
        type: Class<T>,
    ): T? = delegate.get(name, type)

    override fun <T : Any> get(
        index: Int,
        type: Class<T>,
    ): T? = try {
        delegate.get(index, type)
    } catch (ex: IllegalArgumentException) {
        // Remember only failures caused by the type. A subclass such as NumberFormatException points
        // to the value, and a driver may handle SQL NULL differently from other values.
        if (ex.javaClass == IllegalArgumentException::class.java && delegate.get(index) != null) {
            rejectedTypes.add(index, type)
        }
        throw ex
    }
}
