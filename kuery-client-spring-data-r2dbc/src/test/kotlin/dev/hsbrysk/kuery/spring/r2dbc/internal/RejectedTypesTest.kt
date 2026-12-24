package dev.hsbrysk.kuery.spring.r2dbc.internal

import assertk.assertThat
import assertk.assertions.containsExactly
import io.r2dbc.spi.Readable
import io.r2dbc.spi.Row
import io.r2dbc.spi.RowMetadata
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy
import java.util.function.Function

class RejectedTypesTest {
    // Reports whether the type is known to be rejected, then asks the driver like the mappers do.
    private val mapper = Function<Readable, Boolean> { readable ->
        val known = readable.isKnownToReject(0, Int::class.javaObjectType)
        try {
            readable.get(0, Int::class.javaObjectType)
        } catch (@Suppress("SwallowedException") ex: IllegalArgumentException) {
            readable.get(0)
        }
        known
    }

    @Test
    fun `rejected type is known for the following rows of the same result`() {
        val metadata = metadata()
        val known = mapper.applyTo(
            row(metadata, raw = "a") { throw IllegalArgumentException() },
            row(metadata, raw = "b") { throw IllegalArgumentException() },
        )

        assertThat(known).containsExactly(false, true)
    }

    @Test
    fun `rejection for a SQL NULL is not remembered`() {
        val metadata = metadata()
        val known = mapper.applyTo(
            row(metadata, raw = null) { throw IllegalArgumentException() },
            row(metadata, raw = 1) { 1 },
        )

        assertThat(known).containsExactly(false, false)
    }

    @Test
    fun `failure caused by the value is not remembered`() {
        val metadata = metadata()
        val known = mapper.applyTo(
            row(metadata, raw = "x") { throw NumberFormatException() },
            row(metadata, raw = "1") { 1 },
        )

        assertThat(known).containsExactly(false, false)
    }

    @Test
    fun `rejection is not carried over to another result`() {
        val known = mapper.applyTo(
            row(metadata(), raw = "a") { throw IllegalArgumentException() },
            row(metadata(), raw = 1) { 1 },
        )

        assertThat(known).containsExactly(false, false)
    }

    @Test
    fun `rejection is not carried over to another fetch`() {
        val metadata = metadata()
        val row = row(metadata, raw = "a") { throw IllegalArgumentException() }

        assertThat(mapper.applyTo(row) + mapper.applyTo(row)).containsExactly(false, false)
    }

    private fun Function<Readable, Boolean>.applyTo(vararg rows: Row): List<Boolean> {
        val function = rememberingRejectedTypes()
        return rows.map { function.apply(it) }
    }

    private fun metadata(): RowMetadata = Proxy.newProxyInstance(
        javaClass.classLoader,
        arrayOf(RowMetadata::class.java),
    ) { _, method, _ -> error("Unexpected call: $method") } as RowMetadata

    private fun row(
        metadata: RowMetadata,
        raw: Any?,
        typed: () -> Any?,
    ): Row = object : Row {
        override fun getMetadata(): RowMetadata = metadata

        override fun get(index: Int): Any? = raw

        override fun <T : Any> get(
            index: Int,
            type: Class<T>,
        ): T? = type.cast(typed())

        override fun <T : Any> get(
            name: String,
            type: Class<T>,
        ): T? = error("Unexpected call")
    }
}
