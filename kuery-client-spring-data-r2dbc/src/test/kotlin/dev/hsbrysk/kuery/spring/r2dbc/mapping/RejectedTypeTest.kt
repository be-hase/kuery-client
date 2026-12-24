package dev.hsbrysk.kuery.spring.r2dbc.mapping

import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEmpty
import dev.hsbrysk.kuery.core.KueryClient
import dev.hsbrysk.kuery.core.flow
import dev.hsbrysk.kuery.core.list
import dev.hsbrysk.kuery.spring.r2dbc.H2TestDatabase
import dev.hsbrysk.kuery.spring.r2dbc.SpringR2dbcKueryClient
import dev.hsbrysk.kuery.spring.r2dbc.TypedReadRecordingConnectionFactory
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.springframework.core.convert.converter.Converter
import org.springframework.data.convert.ReadingConverter

/**
 * A driver answers `Row.get(int, Class)` for a type it cannot decode with an exception. These tests
 * check that this happens once per query instead of once per row, for every kind of row mapper.
 */
class RejectedTypeTest {
    data class Text(val value: String)

    enum class Letter { A, B }

    @JvmInline
    value class Grade(val value: Letter)

    data class TextRecord(val v: Text)

    class SetterRecord {
        var v: Text? = null
    }

    data class ValueClassRecord(
        val v: Grade,
        val text: Text,
    )

    data class NullableRecord(val v: Letter?)

    @ReadingConverter
    class StringToTextConverter : Converter<String, Text> {
        override fun convert(source: String): Text = Text(source)
    }

    private val connectionFactory = TypedReadRecordingConnectionFactory(H2TestDatabase().connectionFactory)

    private val kueryClient: KueryClient = SpringR2dbcKueryClient.builder()
        .connectionFactory(connectionFactory)
        .converters(listOf(StringToTextConverter()))
        .build()

    @Test
    fun `constructor parameter type is rejected only once per query`() = runTest {
        val records: List<TextRecord> = kueryClient.sql { +"SELECT 'A' AS v UNION ALL SELECT 'B'" }.list()

        assertThat(records).containsExactly(TextRecord(Text("A")), TextRecord(Text("B")))
        assertThat(connectionFactory.rejectedTypes).containsExactly(Text::class.java)
    }

    @Test
    fun `setter property type is rejected only once per query`() = runTest {
        val records: List<SetterRecord> = kueryClient.sql { +"SELECT 'A' AS v UNION ALL SELECT 'B'" }.list()

        assertThat(records.map { it.v }).containsExactly(Text("A"), Text("B"))
        assertThat(connectionFactory.rejectedTypes).containsExactly(Text::class.java)
    }

    @Test
    fun `each parameter type of a row with a value class is rejected only once per query`() = runTest {
        val records: List<ValueClassRecord> =
            kueryClient.sql { +"SELECT 'A' AS v, 'x' AS text UNION ALL SELECT 'B', 'y'" }.list()

        assertThat(records).containsExactly(
            ValueClassRecord(Grade(Letter.A), Text("x")),
            ValueClassRecord(Grade(Letter.B), Text("y")),
        )
        assertThat(connectionFactory.rejectedTypes).containsExactly(Letter::class.java, Text::class.java)
    }

    @Test
    fun `scalar type is rejected only once per query`() = runTest {
        val letters: List<Letter> = kueryClient.sql { +"SELECT 'A' UNION ALL SELECT 'B'" }.list()

        assertThat(letters).containsExactly(Letter.A, Letter.B)
        assertThat(connectionFactory.rejectedTypes).containsExactly(Letter::class.java)
    }

    @Test
    fun `underlying type of a scalar value class is rejected only once per query`() = runTest {
        val grades: List<Grade> = kueryClient.sql { +"SELECT 'A' UNION ALL SELECT 'B'" }.list()

        assertThat(grades).containsExactly(Grade(Letter.A), Grade(Letter.B))
        assertThat(connectionFactory.rejectedTypes).containsExactly(Letter::class.java)
    }

    @Test
    fun `type is rejected only once per collected flow`() = runTest {
        val letters: List<Letter> = kueryClient.sql { +"SELECT 'A' UNION ALL SELECT 'B'" }.flow<Letter>().toList()

        assertThat(letters).containsExactly(Letter.A, Letter.B)
        assertThat(connectionFactory.rejectedTypes).containsExactly(Letter::class.java)
    }

    @Test
    fun `SQL NULL rows keep mapping to null around a rejected type`() = runTest {
        val records: List<NullableRecord> = kueryClient.sql {
            +"SELECT CAST(NULL AS VARCHAR) AS v UNION ALL SELECT 'A' UNION ALL SELECT NULL UNION ALL SELECT 'B'"
        }.list()

        assertThat(records.map { it.v }).containsExactly(null, Letter.A, null, Letter.B)
    }

    @Test
    fun `type the driver supports is not rejected`() = runTest {
        val values: List<String> = kueryClient.sql { +"SELECT 'A' UNION ALL SELECT 'B'" }.list()

        assertThat(values).containsExactly("A", "B")
        assertThat(connectionFactory.rejectedTypes).isEmpty()
    }
}
