package dev.hsbrysk.kuery.spring.jdbc.mysql

import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import dev.hsbrysk.kuery.core.KueryBlockingClient
import dev.hsbrysk.kuery.core.list
import dev.hsbrysk.kuery.core.single
import dev.hsbrysk.kuery.spring.jdbc.ResultSetRecordingDataSource
import dev.hsbrysk.kuery.spring.jdbc.SpringJdbcKueryClient
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * MySQL Connector/J rejects `getObject(int, Instant)` with an SQLException, unlike H2. These tests
 * check that reading an [Instant] does not cause an exception in the driver.
 */
class MySqlInstantRetrievalTest {
    @JvmInline
    value class OccurredAt(val value: Instant)

    data class InstantRecord(val at: Instant)

    data class ValueClassRecord(val at: OccurredAt)

    private val dataSource = ResultSetRecordingDataSource(MySqlTestContainer.dataSource)

    private val kueryClient: KueryBlockingClient = SpringJdbcKueryClient.builder()
        .dataSource(dataSource)
        .build()

    @Test
    fun `Instant property is read without a driver exception`() {
        // when
        val record: InstantRecord =
            kueryClient.sql { +"SELECT CAST('2026-01-02 03:04:05.123456' AS DATETIME(6)) AS at" }.single()

        // then
        assertThat(record).isEqualTo(InstantRecord(EXPECTED))
        assertThat(dataSource.failures).isEmpty()
    }

    @Test
    fun `scalar Instant is read without a driver exception`() {
        // when
        val instants: List<Instant> =
            kueryClient.sql { +"SELECT CAST('2026-01-02 03:04:05.123456' AS DATETIME(6)) AS at" }.list()

        // then
        assertThat(instants).containsExactly(EXPECTED)
        assertThat(dataSource.failures).isEmpty()
    }

    @Test
    fun `value class wrapping an Instant is read without a driver exception`() {
        // when
        val record: ValueClassRecord =
            kueryClient.sql { +"SELECT CAST('2026-01-02 03:04:05.123456' AS DATETIME(6)) AS at" }.single()

        // then
        assertThat(record).isEqualTo(ValueClassRecord(OccurredAt(EXPECTED)))
        assertThat(dataSource.failures).isEmpty()
    }

    companion object {
        private val EXPECTED =
            LocalDateTime.of(2026, 1, 2, 3, 4, 5, 123_456_000).atZone(ZoneId.systemDefault()).toInstant()
    }
}
