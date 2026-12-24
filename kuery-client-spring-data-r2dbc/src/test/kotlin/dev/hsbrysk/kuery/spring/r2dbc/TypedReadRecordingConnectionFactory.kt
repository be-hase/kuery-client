package dev.hsbrysk.kuery.spring.r2dbc

import io.r2dbc.spi.Connection
import io.r2dbc.spi.ConnectionFactory
import io.r2dbc.spi.Result
import io.r2dbc.spi.Row
import io.r2dbc.spi.Statement
import org.reactivestreams.Publisher
import reactor.core.publisher.Flux
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.util.concurrent.CopyOnWriteArrayList
import java.util.function.Function

/**
 * Records the types for which the driver failed `Row.get(int, Class)`. The mappers swallow these
 * exceptions, so they are invisible in the mapped result, but they are expensive when they happen
 * for every row.
 */
internal class TypedReadRecordingConnectionFactory(private val delegate: ConnectionFactory) :
    ConnectionFactory by delegate {
    val rejectedTypes: MutableList<Class<*>> = CopyOnWriteArrayList()

    override fun create(): Publisher<out Connection> =
        Flux.from(delegate.create()).map { wrap(it, Connection::class.java) }.next()

    private fun <T : Any> wrap(
        target: T,
        type: Class<T>,
    ): T = type.cast(
        Proxy.newProxyInstance(javaClass.classLoader, arrayOf(type)) { _, method, args ->
            try {
                wrapResult(method.invoke(target, *args.orEmpty().map(::wrapArgument).toTypedArray()))
            } catch (@Suppress("SwallowedException") ex: InvocationTargetException) {
                if (target is Row && method.name == "get") {
                    (args.getOrNull(1) as? Class<*>)?.let { rejectedTypes += it }
                }
                throw ex.targetException
            }
        },
    )

    // The mapping function passed to Result.map receives the driver's rows.
    @Suppress("UNCHECKED_CAST")
    private fun wrapArgument(argument: Any?): Any? {
        val function = argument as? Function<Any, Any?> ?: return argument
        return Function<Any, Any?> { function.apply(if (it is Row) wrap(it, Row::class.java) else it) }
    }

    private fun wrapResult(result: Any?): Any? = when (result) {
        is Statement -> wrap(result, Statement::class.java)
        is Publisher<*> -> Flux.from(result).map { if (it is Result) wrap(it, Result::class.java) else it }
        else -> result
    }
}
