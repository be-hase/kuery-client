package dev.hsbrysk.kuery.spring.jdbc

import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.SQLException
import javax.sql.DataSource

/**
 * Records how row mapping uses the [ResultSet]. A driver answers `getObject(int, Class)` for a type
 * it does not know, and `findColumn` for an unknown label, with an [SQLException]. That is expensive
 * when it happens for every row, and invisible in the mapped result.
 */
internal class ResultSetRecordingDataSource(private val delegate: DataSource) : DataSource by delegate {
    /** Types passed to `getObject(int, Class)`. */
    val requestedTypes = mutableListOf<Class<*>>()

    /** Exceptions thrown by the result set, including the ones that the mapper swallows. */
    val failures = mutableListOf<SQLException>()

    override fun getConnection(): Connection = wrap(delegate.connection)

    override fun getConnection(
        username: String?,
        password: String?,
    ): Connection = wrap(delegate.getConnection(username, password))

    private fun wrap(connection: Connection): Connection = proxy(connection) { statement ->
        if (statement is PreparedStatement) {
            proxy<PreparedStatement>(statement) { if (it is ResultSet) proxy<ResultSet>(it) else it }
        } else {
            statement
        }
    }

    private inline fun <reified T : Any> proxy(
        target: T,
        crossinline wrapResult: (Any?) -> Any? = { it },
    ): T = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(T::class.java)) { _, method, args ->
        if (target is ResultSet && method.name == "getObject") {
            (args.getOrNull(1) as? Class<*>)?.let { requestedTypes += it }
        }
        try {
            wrapResult(method.invoke(target, *args.orEmpty()))
        } catch (@Suppress("SwallowedException") ex: InvocationTargetException) {
            val cause = ex.targetException
            if (target is ResultSet && cause is SQLException) failures += cause
            throw cause
        }
    } as T
}
