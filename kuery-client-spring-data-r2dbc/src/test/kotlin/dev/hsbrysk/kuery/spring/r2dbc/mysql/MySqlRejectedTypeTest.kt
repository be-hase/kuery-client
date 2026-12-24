package dev.hsbrysk.kuery.spring.r2dbc.mysql

import assertk.assertThat
import assertk.assertions.containsExactly
import dev.hsbrysk.kuery.core.KueryClient
import dev.hsbrysk.kuery.core.list
import dev.hsbrysk.kuery.spring.r2dbc.SpringR2dbcKueryClient
import dev.hsbrysk.kuery.spring.r2dbc.TypedReadRecordingConnectionFactory
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import java.util.UUID

class MySqlRejectedTypeTest {
    enum class Status { ACTIVE, INACTIVE }

    data class StatusRecord(val status: Status)

    private val connectionFactory = TypedReadRecordingConnectionFactory(MySqlTestContainer.connectionFactory)

    private val kueryClient: KueryClient = SpringR2dbcKueryClient.builder()
        .connectionFactory(connectionFactory)
        .build()

    @Test
    fun `driver is asked for an enum only once per query`() = runTest {
        // when
        val records: List<StatusRecord> = kueryClient.sql {
            +"SELECT 'ACTIVE' AS status UNION ALL SELECT 'INACTIVE' UNION ALL SELECT 'ACTIVE'"
        }.list()

        // then
        assertThat(records.map { it.status }).containsExactly(Status.ACTIVE, Status.INACTIVE, Status.ACTIVE)
        assertThat(connectionFactory.rejectedTypes).containsExactly(Status::class.java)
    }

    @Test
    fun `driver is asked for a UUID in a character column only once per query`() = runTest {
        // given
        val first = "00000000-0000-0000-0000-000000000001"
        val second = "00000000-0000-0000-0000-000000000002"

        // when
        val ids: List<UUID> = kueryClient.sql { +"SELECT $first AS id UNION ALL SELECT $second" }.list()

        // then
        assertThat(ids).containsExactly(UUID.fromString(first), UUID.fromString(second))
        assertThat(connectionFactory.rejectedTypes).containsExactly(UUID::class.java)
    }
}
