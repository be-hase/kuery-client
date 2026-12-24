package dev.hsbrysk.kuery.spring.jdbc.mapping

import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEmpty
import dev.hsbrysk.kuery.core.KueryBlockingClient
import dev.hsbrysk.kuery.core.list
import dev.hsbrysk.kuery.spring.jdbc.H2TestDatabase
import dev.hsbrysk.kuery.spring.jdbc.ResultSetRecordingDataSource
import dev.hsbrysk.kuery.spring.jdbc.SpringJdbcKueryClient
import org.junit.jupiter.api.Test

/**
 * `ResultSet.findColumn` answers an unknown label with an SQLException, which is expensive when it
 * happens for every row. These tests record the exceptions the result set throws.
 */
class ValueClassColumnLookupTest {
    @JvmInline
    value class CustomerId(val value: Long)

    data class Customer(
        val id: CustomerId,
        val billingEmail: String,
    )

    private val dataSource = ResultSetRecordingDataSource(H2TestDatabase().dataSource)

    private val kueryClient: KueryBlockingClient = SpringJdbcKueryClient.builder()
        .dataSource(dataSource)
        .build()

    @Test
    fun `snake_case column is found without a failed lookup`() {
        // when
        val customers: List<Customer> = kueryClient.sql { +"SELECT 1 AS id, 'a' AS billing_email" }.list()

        // then
        assertThat(customers).containsExactly(Customer(CustomerId(1), "a"))
        assertThat(dataSource.failures).isEmpty()
    }

    @Test
    fun `camelCase column is found without a failed lookup`() {
        // when
        val customers: List<Customer> = kueryClient.sql { +"SELECT 1 AS id, 'a' AS billingEmail" }.list()

        // then
        assertThat(customers).containsExactly(Customer(CustomerId(1), "a"))
        assertThat(dataSource.failures).isEmpty()
    }
}
