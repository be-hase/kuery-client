package dev.hsbrysk.kuery.spring.jdbc.mapping

import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEmpty
import dev.hsbrysk.kuery.core.KueryBlockingClient
import dev.hsbrysk.kuery.core.list
import dev.hsbrysk.kuery.spring.jdbc.H2TestDatabase
import dev.hsbrysk.kuery.spring.jdbc.SpringJdbcKueryClient
import org.junit.jupiter.api.Test
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.SQLException
import javax.sql.DataSource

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

    private val resultSetFailures = mutableListOf<SQLException>()

    private val kueryClient: KueryBlockingClient = SpringJdbcKueryClient.builder()
        .dataSource(recordingFailures(H2TestDatabase().dataSource))
        .build()

    @Test
    fun `snake_case column is found without a failed lookup`() {
        // when
        val customers: List<Customer> = kueryClient.sql { +"SELECT 1 AS id, 'a' AS billing_email" }.list()

        // then
        assertThat(customers).containsExactly(Customer(CustomerId(1), "a"))
        assertThat(resultSetFailures).isEmpty()
    }

    @Test
    fun `camelCase column is found without a failed lookup`() {
        // when
        val customers: List<Customer> = kueryClient.sql { +"SELECT 1 AS id, 'a' AS billingEmail" }.list()

        // then
        assertThat(customers).containsExactly(Customer(CustomerId(1), "a"))
        assertThat(resultSetFailures).isEmpty()
    }

    private fun recordingFailures(dataSource: DataSource): DataSource = proxy<DataSource>(dataSource) { connection ->
        if (connection !is Connection) return@proxy connection
        proxy<Connection>(connection) { statement ->
            if (statement !is PreparedStatement) return@proxy statement
            proxy<PreparedStatement>(statement) { resultSet ->
                if (resultSet is ResultSet) proxy<ResultSet>(resultSet) { it } else resultSet
            }
        }
    }

    private inline fun <reified T : Any> proxy(
        target: T,
        crossinline wrapResult: (Any?) -> Any?,
    ): T = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(T::class.java)) { _, method, args ->
        try {
            wrapResult(method.invoke(target, *args.orEmpty()))
        } catch (@Suppress("SwallowedException") ex: InvocationTargetException) {
            val cause = ex.targetException
            if (target is ResultSet && cause is SQLException) resultSetFailures += cause
            throw cause
        }
    } as T
}
