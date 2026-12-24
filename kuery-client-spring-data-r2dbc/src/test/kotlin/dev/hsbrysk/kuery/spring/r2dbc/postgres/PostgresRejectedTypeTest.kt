package dev.hsbrysk.kuery.spring.r2dbc.postgres

import assertk.assertThat
import assertk.assertions.containsExactly
import dev.hsbrysk.kuery.core.KueryClient
import dev.hsbrysk.kuery.core.list
import dev.hsbrysk.kuery.spring.r2dbc.SpringR2dbcKueryClient
import dev.hsbrysk.kuery.spring.r2dbc.TypedReadRecordingConnectionFactory
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

class PostgresRejectedTypeTest {
    enum class Status { ACTIVE, INACTIVE }

    data class StatusRecord(val status: Status)

    private val connectionFactory = TypedReadRecordingConnectionFactory(PostgresTestContainer.connectionFactory)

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
}
