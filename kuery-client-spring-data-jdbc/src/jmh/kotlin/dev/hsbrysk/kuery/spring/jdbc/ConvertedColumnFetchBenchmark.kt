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

/*
Run settings (fork = 1, 1 warmup + 2 measurement iterations of 2s) come from conventions.jmh, so
Cnt = 2 and there is no error interval; the scores below are a single directional measurement.

Asking the driver for the converted type first (one SQLException per converted column):
Benchmark                                                     Mode  Cnt      Score   Error  Units
ConvertedColumnFetchBenchmark.convertedColumns                avgt    2  11604.169          us/op
ConvertedColumnFetchBenchmark.convertedColumnsWithValueClass  avgt    2  11647.764          us/op
ConvertedColumnFetchBenchmark.stringColumns                   avgt    2    752.104          us/op

Reading the raw value first (current):
Benchmark                                                     Mode  Cnt     Score   Error  Units
ConvertedColumnFetchBenchmark.convertedColumns                avgt    2  1032.908          us/op
ConvertedColumnFetchBenchmark.convertedColumnsWithValueClass  avgt    2   843.787          us/op
ConvertedColumnFetchBenchmark.stringColumns                   avgt    2   804.875          us/op
 */

/**
 * End-to-end fetch of 1000 rows with four VARCHAR columns from in-memory H2. [stringColumns] is the
 * reference; the others map the same columns to a type that only a reading converter can produce.
 *
 * Property names are single words on purpose: the value class mapper looks up a multi-word name in
 * its lowercased form before the underscored one, and the failed lookup would dominate the score.
 */
@OptIn(DelicateKueryClientApi::class)
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
open class ConvertedColumnFetchBenchmark {
    data class ContactPoint(val value: String)

    @JvmInline
    value class ContactId(val value: Long)

    data class StringContact(
        val id: Long,
        val email: String,
        val phone: String,
        val fax: String,
        val website: String,
    )

    data class ConvertedContact(
        val id: Long,
        val email: ContactPoint,
        val phone: ContactPoint,
        val fax: ContactPoint,
        val website: ContactPoint,
    )

    data class ValueClassIdContact(
        val id: ContactId,
        val email: ContactPoint,
        val phone: ContactPoint,
        val fax: ContactPoint,
        val website: ContactPoint,
    )

    @ReadingConverter
    class StringToContactPointConverter : Converter<String, ContactPoint> {
        override fun convert(source: String): ContactPoint = ContactPoint(source)
    }

    private lateinit var kueryClient: KueryBlockingClient

    @Setup
    fun setup() {
        val dataSource = JdbcDataSource().apply {
            setURL("jdbc:h2:mem:converted_bench;DB_CLOSE_DELAY=-1")
            user = "sa"
        }
        val jdbcClient = JdbcClient.create(dataSource)
        jdbcClient.sql("DROP TABLE IF EXISTS contacts").update()
        jdbcClient.sql(
            """
            CREATE TABLE contacts (
                id BIGINT PRIMARY KEY,
                email VARCHAR(64) NOT NULL,
                phone VARCHAR(64) NOT NULL,
                fax VARCHAR(64) NOT NULL,
                website VARCHAR(64) NOT NULL
            )
            """.trimIndent(),
        ).update()
        val values = (1..1000).joinToString(", ") {
            "($it, 'user$it@example.com', 'phone$it', 'fax$it', 'website$it')"
        }
        jdbcClient.sql("INSERT INTO contacts VALUES $values").update()
        kueryClient = SpringJdbcKueryClient.builder()
            .dataSource(dataSource)
            .converters(listOf(StringToContactPointConverter()))
            .build()
    }

    @Benchmark
    fun stringColumns(): List<StringContact> = kueryClient.sql { addUnsafe(SQL) }.list()

    @Benchmark
    fun convertedColumns(): List<ConvertedContact> = kueryClient.sql { addUnsafe(SQL) }.list()

    @Benchmark
    fun convertedColumnsWithValueClass(): List<ValueClassIdContact> = kueryClient.sql { addUnsafe(SQL) }.list()

    companion object {
        private const val SQL = "SELECT id, email, phone, fax, website FROM contacts"
    }
}
