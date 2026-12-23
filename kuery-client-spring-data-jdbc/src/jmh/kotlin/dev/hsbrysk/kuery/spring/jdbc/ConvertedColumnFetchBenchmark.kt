package dev.hsbrysk.kuery.spring.jdbc

import dev.hsbrysk.kuery.core.DelicateKueryClientApi
import dev.hsbrysk.kuery.core.KueryBlockingClient
import dev.hsbrysk.kuery.core.list
import org.h2.jdbcx.JdbcDataSource
import org.openjdk.jmh.annotations.Benchmark
import org.openjdk.jmh.annotations.BenchmarkMode
import org.openjdk.jmh.annotations.Mode
import org.openjdk.jmh.annotations.OutputTimeUnit
import org.openjdk.jmh.annotations.Scope
import org.openjdk.jmh.annotations.Setup
import org.openjdk.jmh.annotations.State
import org.springframework.core.convert.converter.Converter
import org.springframework.data.convert.ReadingConverter
import org.springframework.jdbc.core.simple.JdbcClient
import java.util.concurrent.TimeUnit

/**
 * End-to-end fetch of 1000 rows with four VARCHAR columns from in-memory H2. [stringColumns] is the
 * reference; the others map the same columns to a type that only a reading converter can produce.
 */
@OptIn(DelicateKueryClientApi::class)
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
open class ConvertedColumnFetchBenchmark {
    data class Text(val value: String)

    @JvmInline
    value class Id(val value: Long)

    data class StringRow(
        val id: Long,
        val a: String,
        val b: String,
        val c: String,
        val d: String,
    )

    data class ConvertedRow(
        val id: Long,
        val a: Text,
        val b: Text,
        val c: Text,
        val d: Text,
    )

    data class ValueClassIdConvertedRow(
        val id: Id,
        val a: Text,
        val b: Text,
        val c: Text,
        val d: Text,
    )

    @ReadingConverter
    class StringToTextConverter : Converter<String, Text> {
        override fun convert(source: String): Text = Text(source)
    }

    private lateinit var kueryClient: KueryBlockingClient

    @Setup
    fun setup() {
        val dataSource = JdbcDataSource().apply {
            setURL("jdbc:h2:mem:converted_bench;DB_CLOSE_DELAY=-1")
            user = "sa"
        }
        val jdbcClient = JdbcClient.create(dataSource)
        jdbcClient.sql("DROP TABLE IF EXISTS records").update()
        jdbcClient.sql(
            "CREATE TABLE records (id BIGINT PRIMARY KEY, a VARCHAR(64), b VARCHAR(64), c VARCHAR(64), d VARCHAR(64))",
        ).update()
        val values = (1..1000).joinToString(", ") { "($it, 'a$it', 'b$it', 'c$it', 'd$it')" }
        jdbcClient.sql("INSERT INTO records VALUES $values").update()
        kueryClient = SpringJdbcKueryClient.builder()
            .dataSource(dataSource)
            .converters(listOf(StringToTextConverter()))
            .build()
    }

    @Benchmark
    fun stringColumns(): List<StringRow> = kueryClient.sql { addUnsafe(SQL) }.list()

    @Benchmark
    fun convertedColumns(): List<ConvertedRow> = kueryClient.sql { addUnsafe(SQL) }.list()

    @Benchmark
    fun convertedColumnsWithValueClass(): List<ValueClassIdConvertedRow> = kueryClient.sql { addUnsafe(SQL) }.list()

    companion object {
        private const val SQL = "SELECT id, a, b, c, d FROM records"
    }
}
