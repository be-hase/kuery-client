package dev.hsbrysk.kuery.spring.jdbc.mapping

import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import dev.hsbrysk.kuery.core.KueryBlockingClient
import dev.hsbrysk.kuery.core.list
import dev.hsbrysk.kuery.core.single
import dev.hsbrysk.kuery.spring.jdbc.H2TestDatabase
import dev.hsbrysk.kuery.spring.jdbc.ResultSetRecordingDataSource
import dev.hsbrysk.kuery.spring.jdbc.SpringJdbcKueryClient
import org.junit.jupiter.api.Test
import org.springframework.core.convert.converter.Converter
import org.springframework.data.convert.ReadingConverter
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Drivers answer `getObject(int, Class)` for a type they do not know with an SQLException, which is
 * expensive when it happens for every column of every row. These tests record the types the driver
 * is asked for.
 */
class ConvertedColumnRetrievalTest {
    data class Text(val value: String)

    @JvmInline
    value class Id(val value: Long)

    @JvmInline
    value class Title(val value: Text)

    data class ConstructorRecord(val text: Text)

    class SetterRecord {
        var text: Text? = null
    }

    data class RecordWithValueClass(
        val id: Id,
        val text: Text,
    )

    data class RecordWithNestedText(val text: Title)

    data class ListRecord(val text: List<String>)

    data class NullableRecord(val text: Text?)

    data class TemporalRecord(val at: LocalDateTime)

    data class InstantRecord(val at: Instant)

    @JvmInline
    value class OccurredAt(val value: Instant)

    data class RecordWithNestedInstant(val at: OccurredAt)

    @ReadingConverter
    class StringToTextConverter : Converter<String, Text> {
        override fun convert(source: String): Text = Text(source)
    }

    private val dataSource = ResultSetRecordingDataSource(H2TestDatabase().dataSource)

    private val kueryClient: KueryBlockingClient = SpringJdbcKueryClient.builder()
        .dataSource(dataSource)
        .converters(listOf(StringToTextConverter()))
        .build()

    @Test
    fun `constructor parameter read by a converter is not requested from the driver by type`() {
        // when
        val record: ConstructorRecord = kueryClient.sql { +"SELECT 'a' AS text" }.single()

        // then
        assertThat(record).isEqualTo(ConstructorRecord(Text("a")))
        assertThat(dataSource.requestedTypes).isEmpty()
    }

    @Test
    fun `setter property read by a converter is not requested from the driver by type`() {
        // when
        val record: SetterRecord = kueryClient.sql { +"SELECT 'a' AS text" }.single()

        // then
        assertThat(record.text).isEqualTo(Text("a"))
        assertThat(dataSource.requestedTypes).isEmpty()
    }

    @Test
    fun `converted parameter next to a value class is not requested from the driver by type`() {
        // when
        val record: RecordWithValueClass = kueryClient.sql { +"SELECT 1 AS id, 'a' AS text" }.single()

        // then
        assertThat(record).isEqualTo(RecordWithValueClass(Id(1), Text("a")))
        assertThat(dataSource.requestedTypes.filter { it == Text::class.java }).isEmpty()
    }

    @Test
    fun `value class underlying type read by a converter is not requested from the driver by type`() {
        // when
        val record: RecordWithNestedText = kueryClient.sql { +"SELECT 'a' AS text" }.single()

        // then
        assertThat(record).isEqualTo(RecordWithNestedText(Title(Text("a"))))
        assertThat(dataSource.requestedTypes).isEmpty()
    }

    @Test
    fun `collection parameter is not requested from the driver by type`() {
        // when
        val record: ListRecord = kueryClient.sql { +"SELECT 'a,b' AS text" }.single()

        // then
        assertThat(record).isEqualTo(ListRecord(listOf("a", "b")))
        assertThat(dataSource.requestedTypes).isEmpty()
    }

    @Test
    fun `SQL NULL in a converted column maps to null`() {
        // when
        val record: NullableRecord = kueryClient.sql { +"SELECT CAST(NULL AS VARCHAR) AS text" }.single()

        // then
        assertThat(record).isEqualTo(NullableRecord(null))
    }

    @Test
    fun `type the driver supports is still requested from the driver`() {
        // when
        val record: TemporalRecord = kueryClient.sql { +"SELECT TIMESTAMP '2026-01-02 03:04:05' AS at" }.single()

        // then
        assertThat(record).isEqualTo(TemporalRecord(LocalDateTime.of(2026, 1, 2, 3, 4, 5)))
        assertThat(dataSource.requestedTypes).containsExactly(LocalDateTime::class.java)
    }

    @Test
    fun `Instant parameter is not requested from the driver by type`() {
        // when
        val record: InstantRecord = kueryClient.sql { +"SELECT TIMESTAMP '2026-01-02 03:04:05.123456' AS at" }.single()

        // then
        assertThat(record).isEqualTo(InstantRecord(EXPECTED_INSTANT))
        assertThat(dataSource.requestedTypes).isEmpty()
    }

    @Test
    fun `scalar Instant is not requested from the driver by type`() {
        // when
        val instants: List<Instant> = kueryClient.sql { +"SELECT TIMESTAMP '2026-01-02 03:04:05.123456' AS at" }.list()

        // then
        assertThat(instants).containsExactly(EXPECTED_INSTANT)
        assertThat(dataSource.requestedTypes).isEmpty()
    }

    @Test
    fun `value class wrapping an Instant is not requested from the driver by type`() {
        // when
        val record: RecordWithNestedInstant =
            kueryClient.sql { +"SELECT TIMESTAMP '2026-01-02 03:04:05.123456' AS at" }.single()

        // then
        assertThat(record).isEqualTo(RecordWithNestedInstant(OccurredAt(EXPECTED_INSTANT)))
        assertThat(dataSource.requestedTypes).isEmpty()
    }

    @Test
    fun `Instant in a DATE column is still requested from the driver`() {
        // when
        val record: InstantRecord = kueryClient.sql { +"SELECT DATE '2026-01-02' AS at" }.single()

        // then
        val startOfDay = LocalDate.of(2026, 1, 2).atStartOfDay(ZoneId.systemDefault()).toInstant()
        assertThat(record).isEqualTo(InstantRecord(startOfDay))
        assertThat(dataSource.requestedTypes).containsExactly(Instant::class.java)
    }

    companion object {
        private val EXPECTED_INSTANT =
            LocalDateTime.of(2026, 1, 2, 3, 4, 5, 123_456_000).atZone(ZoneId.systemDefault()).toInstant()
    }
}
