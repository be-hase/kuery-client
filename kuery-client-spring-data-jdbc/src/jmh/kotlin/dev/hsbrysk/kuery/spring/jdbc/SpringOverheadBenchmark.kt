package dev.hsbrysk.kuery.spring.jdbc

import dev.hsbrysk.kuery.core.KueryBlockingClient
import dev.hsbrysk.kuery.core.list
import dev.hsbrysk.kuery.core.single
import dev.hsbrysk.kuery.core.values
import org.h2.jdbcx.JdbcDataSource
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
import org.springframework.jdbc.core.DataClassRowMapper
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.jdbc.datasource.SingleConnectionDataSource
import java.util.concurrent.TimeUnit

/**
 * Compares this client with the Spring [JdbcClient] it is built on. Every benchmark runs once per
 * [client], and `checkSpringOverhead` fails when the kuery run costs too much more than the spring
 * run (see `conventions.spring-overhead`).
 *
 * The spring side of [convertedColumns], [enumColumns], and [valueClassColumns] reads the same
 * columns as plain strings. Spring itself is slow or unable to read some of these types, so
 * comparing with the same type would hide a regression.
 *
 * It maps rows with [DataClassRowMapper], which this client builds on. The mapper that [JdbcClient]
 * picks for a class by default allocates more, and would leave more room for a regression.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
open class SpringOverheadBenchmark {
    @Param("kuery", "spring")
    lateinit var client: String

    private lateinit var dataSource: SingleConnectionDataSource
    private lateinit var queries: Queries

    @Setup
    fun setup() {
        val h2 = JdbcDataSource().apply {
            setURL("jdbc:h2:mem:spring_overhead")
            user = "sa"
        }
        // One shared connection keeps the cost of opening H2 connections out of the scores.
        dataSource = SingleConnectionDataSource(h2.connection, true)
        val jdbcClient = JdbcClient.create(dataSource)
        jdbcClient.sql(
            """
            CREATE TABLE contacts (
                contact_id BIGINT PRIMARY KEY,
                display_name VARCHAR(64) NOT NULL,
                email_address VARCHAR(64) NOT NULL,
                contact_status VARCHAR(64) NOT NULL
            )
            """.trimIndent(),
        ).update()
        jdbcClient.sql("CREATE TABLE bind_target (id BIGINT PRIMARY KEY, name VARCHAR(64) NOT NULL)").update()
        val rows = (1..ROWS).joinToString(", ") { "($it, 'name$it', 'user$it@example.com', 'ACTIVE')" }
        jdbcClient.sql("INSERT INTO contacts VALUES $rows").update()
        queries = when (client) {
            "kuery" -> KueryQueries(
                SpringJdbcKueryClient.builder()
                    .dataSource(dataSource)
                    .converters(listOf(StringToEmailConverter()))
                    .build(),
            )
            else -> SpringQueries(jdbcClient)
        }
    }

    @TearDown
    fun tearDown() {
        dataSource.destroy()
    }

    @Benchmark
    fun singleRow(): Any = queries.singleRow(1)

    @Benchmark
    fun scalars(): Any = queries.scalars()

    @Benchmark
    fun plainColumns(): Any = queries.plainColumns()

    @Benchmark
    fun convertedColumns(): Any = queries.convertedColumns()

    @Benchmark
    fun enumColumns(): Any = queries.enumColumns()

    @Benchmark
    fun valueClassColumns(): Any = queries.valueClassColumns()

    @Benchmark
    fun manyParameters(): Any = queries.manyParameters(NEW_ROWS)

    private interface Queries {
        fun singleRow(id: Long): Any
        fun scalars(): Any
        fun plainColumns(): Any
        fun convertedColumns(): Any
        fun enumColumns(): Any
        fun valueClassColumns(): Any
        fun manyParameters(rows: List<NewRow>): Any
    }

    private class KueryQueries(private val client: KueryBlockingClient) : Queries {
        override fun singleRow(id: Long): Any =
            client.sql { +"SELECT * FROM contacts WHERE contact_id = $id" }.single<Contact>()

        override fun scalars(): Any = client.sql { +"SELECT display_name FROM contacts" }.list<String>()

        override fun plainColumns(): Any = client.sql { +"SELECT * FROM contacts" }.list<Contact>()

        override fun convertedColumns(): Any = client.sql { +"SELECT * FROM contacts" }.list<ConvertedContact>()

        override fun enumColumns(): Any = client.sql { +"SELECT * FROM contacts" }.list<EnumContact>()

        override fun valueClassColumns(): Any = client.sql { +"SELECT * FROM contacts" }.list<ValueClassContact>()

        override fun manyParameters(rows: List<NewRow>): Any = client.sql {
            +"MERGE INTO bind_target (id, name)"
            values(rows) { listOf(it.id, it.name) }
        }.rowsUpdated()
    }

    private class SpringQueries(private val client: JdbcClient) : Queries {
        private val contactMapper = DataClassRowMapper(Contact::class.java)

        override fun singleRow(id: Long): Any = client.sql("SELECT * FROM contacts WHERE contact_id = :id")
            .param("id", id)
            .query(contactMapper)
            .single()

        override fun scalars(): Any = client.sql("SELECT display_name FROM contacts").query(String::class.java).list()

        override fun plainColumns(): Any = client.sql("SELECT * FROM contacts").query(contactMapper).list()

        override fun convertedColumns(): Any = plainColumns()

        override fun enumColumns(): Any = plainColumns()

        override fun valueClassColumns(): Any = plainColumns()

        override fun manyParameters(rows: List<NewRow>): Any {
            val placeholders = rows.indices.joinToString(", ") { "(:id$it, :name$it)" }
            val parameters = HashMap<String, Any>()
            rows.forEachIndexed { index, row ->
                parameters["id$index"] = row.id
                parameters["name$index"] = row.name
            }
            return client.sql("MERGE INTO bind_target (id, name) VALUES $placeholders").params(parameters).update()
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
