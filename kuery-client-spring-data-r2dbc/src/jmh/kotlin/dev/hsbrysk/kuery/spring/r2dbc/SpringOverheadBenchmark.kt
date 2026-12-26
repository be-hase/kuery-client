package dev.hsbrysk.kuery.spring.r2dbc

import dev.hsbrysk.kuery.core.KueryClient
import dev.hsbrysk.kuery.core.list
import dev.hsbrysk.kuery.core.single
import dev.hsbrysk.kuery.core.values
import io.r2dbc.h2.H2ConnectionConfiguration
import io.r2dbc.h2.H2ConnectionFactory
import kotlinx.coroutines.reactor.awaitSingle
import kotlinx.coroutines.runBlocking
import org.openjdk.jmh.annotations.Benchmark
import org.openjdk.jmh.annotations.BenchmarkMode
import org.openjdk.jmh.annotations.Mode
import org.openjdk.jmh.annotations.OutputTimeUnit
import org.openjdk.jmh.annotations.Param
import org.openjdk.jmh.annotations.Scope
import org.openjdk.jmh.annotations.Setup
import org.openjdk.jmh.annotations.State
import org.openjdk.jmh.annotations.TearDown
import org.springframework.core.convert.converter.Converter
import org.springframework.data.convert.ReadingConverter
import org.springframework.r2dbc.connection.SingleConnectionFactory
import org.springframework.r2dbc.core.DatabaseClient
import java.util.concurrent.TimeUnit

/**
 * Compares this client with the Spring [DatabaseClient] it is built on. Every benchmark runs once per
 * [client], and `checkSpringOverhead` fails when the kuery run costs too much more than the spring
 * run (see `conventions.spring-overhead`).
 *
 * The spring side of [convertedColumns], [enumColumns], and [valueClassColumns] reads the same
 * columns as plain strings. Spring itself is slow or unable to read some of these types, so
 * comparing with the same type would hide a regression.
 *
 * It also reads the id as a nullable [Long]. For a non-null one Spring asks the driver for the
 * primitive type, which r2dbc-h2 rejects with an exception on every row, and that makes Spring
 * several times slower than this client. [SpringContact] compares with Spring at its best.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
open class SpringOverheadBenchmark {
    @Param("kuery", "spring")
    lateinit var client: String

    private lateinit var connectionFactory: SingleConnectionFactory
    private lateinit var queries: Queries

    @Setup
    fun setup() {
        val h2 = H2ConnectionFactory(
            H2ConnectionConfiguration.builder().inMemory("spring_overhead").username("sa").build(),
        )
        // One shared connection keeps the cost of opening H2 connections out of the scores.
        connectionFactory = SingleConnectionFactory(h2.create().block()!!, h2.metadata, true)
        val databaseClient = DatabaseClient.create(connectionFactory)
        databaseClient.sql(
            """
            CREATE TABLE contacts (
                contact_id BIGINT PRIMARY KEY,
                display_name VARCHAR(64) NOT NULL,
                email_address VARCHAR(64) NOT NULL,
                contact_status VARCHAR(64) NOT NULL
            )
            """.trimIndent(),
        ).then().block()
        databaseClient.sql("CREATE TABLE bind_target (id BIGINT PRIMARY KEY, name VARCHAR(64) NOT NULL)").then().block()
        val rows = (1..ROWS).joinToString(", ") { "($it, 'name$it', 'user$it@example.com', 'ACTIVE')" }
        databaseClient.sql("INSERT INTO contacts VALUES $rows").then().block()
        queries = when (client) {
            "kuery" -> KueryQueries(
                SpringR2dbcKueryClient.builder()
                    .connectionFactory(connectionFactory)
                    .converters(listOf(StringToEmailConverter()))
                    .build(),
            )
            else -> SpringQueries(databaseClient)
        }
    }

    @TearDown
    fun tearDown() {
        connectionFactory.destroy()
    }

    @Benchmark
    fun singleRow(): Any = runBlocking { queries.singleRow(1) }

    @Benchmark
    fun scalars(): Any = runBlocking { queries.scalars() }

    @Benchmark
    fun plainColumns(): Any = runBlocking { queries.plainColumns() }

    @Benchmark
    fun convertedColumns(): Any = runBlocking { queries.convertedColumns() }

    @Benchmark
    fun enumColumns(): Any = runBlocking { queries.enumColumns() }

    @Benchmark
    fun valueClassColumns(): Any = runBlocking { queries.valueClassColumns() }

    @Benchmark
    fun manyParameters(): Any = runBlocking { queries.manyParameters(NEW_ROWS) }

    private interface Queries {
        suspend fun singleRow(id: Long): Any
        suspend fun scalars(): Any
        suspend fun plainColumns(): Any
        suspend fun convertedColumns(): Any
        suspend fun enumColumns(): Any
        suspend fun valueClassColumns(): Any
        suspend fun manyParameters(rows: List<NewRow>): Any
    }

    private class KueryQueries(private val client: KueryClient) : Queries {
        override suspend fun singleRow(id: Long): Any =
            client.sql { +"SELECT * FROM contacts WHERE contact_id = $id" }.single<Contact>()

        override suspend fun scalars(): Any = client.sql { +"SELECT display_name FROM contacts" }.list<String>()

        override suspend fun plainColumns(): Any = client.sql { +"SELECT * FROM contacts" }.list<Contact>()

        override suspend fun convertedColumns(): Any = client.sql { +"SELECT * FROM contacts" }.list<ConvertedContact>()

        override suspend fun enumColumns(): Any = client.sql { +"SELECT * FROM contacts" }.list<EnumContact>()

        override suspend fun valueClassColumns(): Any =
            client.sql { +"SELECT * FROM contacts" }.list<ValueClassContact>()

        override suspend fun manyParameters(rows: List<NewRow>): Any = client.sql {
            +"MERGE INTO bind_target (id, name)"
            values(rows) { listOf(it.id, it.name) }
        }.rowsUpdated()
    }

    private class SpringQueries(private val client: DatabaseClient) : Queries {
        override suspend fun singleRow(id: Long): Any = client.sql("SELECT * FROM contacts WHERE contact_id = :id")
            .bind("id", id)
            .mapProperties(SpringContact::class.java)
            .one()
            .awaitSingle()

        override suspend fun scalars(): Any = client.sql("SELECT display_name FROM contacts")
            .mapValue(String::class.java)
            .all()
            .collectList()
            .awaitSingle()

        override suspend fun plainColumns(): Any = client.sql("SELECT * FROM contacts")
            .mapProperties(SpringContact::class.java)
            .all()
            .collectList()
            .awaitSingle()

        override suspend fun convertedColumns(): Any = plainColumns()

        override suspend fun enumColumns(): Any = plainColumns()

        override suspend fun valueClassColumns(): Any = plainColumns()

        override suspend fun manyParameters(rows: List<NewRow>): Any {
            val placeholders = rows.indices.joinToString(", ") { "(:id$it, :name$it)" }
            val parameters = HashMap<String, Any>()
            rows.forEachIndexed { index, row ->
                parameters["id$index"] = row.id
                parameters["name$index"] = row.name
            }
            return client.sql("MERGE INTO bind_target (id, name) VALUES $placeholders")
                .bindValues(parameters)
                .fetch()
                .rowsUpdated()
                .awaitSingle()
        }
    }

    data class NewRow(
        val id: Long,
        val name: String,
    )

    data class Email(val value: String)

    enum class Status { ACTIVE }

    @JvmInline
    value class ContactId(val value: Long)

    @JvmInline
    value class DisplayName(val value: String)

    data class Contact(
        val contactId: Long,
        val displayName: String,
        val emailAddress: String,
        val contactStatus: String,
    )

    data class SpringContact(
        val contactId: Long?,
        val displayName: String,
        val emailAddress: String,
        val contactStatus: String,
    )

    data class ConvertedContact(
        val contactId: Long,
        val displayName: String,
        val emailAddress: Email,
        val contactStatus: String,
    )

    data class EnumContact(
        val contactId: Long,
        val displayName: String,
        val emailAddress: String,
        val contactStatus: Status,
    )

    data class ValueClassContact(
        val contactId: ContactId,
        val displayName: DisplayName,
        val emailAddress: String,
        val contactStatus: String,
    )

    @ReadingConverter
    class StringToEmailConverter : Converter<String, Email> {
        override fun convert(source: String): Email = Email(source)
    }

    companion object {
        private const val ROWS = 1000

        // Two parameters per row.
        private val NEW_ROWS = (1L..1000L).map { NewRow(it, "name$it") }
    }
}
