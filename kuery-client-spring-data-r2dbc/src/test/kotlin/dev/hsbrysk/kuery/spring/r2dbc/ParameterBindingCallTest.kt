package dev.hsbrysk.kuery.spring.r2dbc

import assertk.assertThat
import assertk.assertions.containsExactly
import dev.hsbrysk.kuery.core.values
import dev.hsbrysk.kuery.spring.r2dbc.internal.DefaultSpringR2dbcKueryClient
import org.junit.jupiter.api.Test
import org.springframework.core.convert.support.DefaultConversionService
import org.springframework.data.r2dbc.convert.R2dbcCustomConversions
import org.springframework.data.r2dbc.dialect.H2Dialect
import org.springframework.r2dbc.core.DatabaseClient
import org.springframework.r2dbc.core.DatabaseClient.GenericExecuteSpec
import java.lang.reflect.Proxy

/**
 * `GenericExecuteSpec` is immutable: every bind call copies all parameters bound so far. Binding one
 * by one therefore takes quadratic time, which made large `values(...)` inserts take seconds.
 */
class ParameterBindingCallTest {
    private val bindCalls = mutableListOf<String>()

    private val kueryClient = DefaultSpringR2dbcKueryClient(
        databaseClient = recording<DatabaseClient>(DatabaseClient.create(H2TestDatabase().connectionFactory)),
        conversionService = DefaultConversionService(),
        customConversions = R2dbcCustomConversions.of(H2Dialect.INSTANCE, emptyList<Any>()),
        observationRegistry = null,
        observationConvention = null,
        enableAutoSqlIdGeneration = false,
    )

    @Test
    fun `all parameters are bound with a single call`() {
        // when
        kueryClient.sql {
            +"INSERT INTO users (id, name)"
            values(listOf(listOf(1, "a"), listOf(2, null), listOf(3, "c")))
        }

        // then
        assertThat(bindCalls).containsExactly("bindValues")
    }

    private inline fun <reified T : Any> recording(target: T): T = recording(target, T::class.java)

    private fun <T : Any> recording(
        target: T,
        type: Class<T>,
    ): T = type.cast(
        Proxy.newProxyInstance(javaClass.classLoader, arrayOf(type)) { _, method, args ->
            if (method.name.startsWith("bind")) bindCalls += method.name
            val result = method.invoke(target, *args.orEmpty())
            if (result is GenericExecuteSpec) recording(result, GenericExecuteSpec::class.java) else result
        },
    )
}
