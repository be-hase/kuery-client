package dev.hsbrysk.kuery.spring.r2dbc.postgres

import assertk.assertThat
import assertk.assertions.containsExactly
import dev.hsbrysk.kuery.core.list
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

/**
 * The PostgreSQL driver rejects reading an array column as a non-array type with an
 * IllegalArgumentException when the array has elements, but with a ClassCastException when it is
 * empty. Both must lead to the fallback conversion.
 */
class PostgresEmptyArrayFetchTest {
    @JvmInline
    value class Tags(val value: List<String>)

    data class Article(val tags: Tags)

    private val kueryClient = PostgresTestContainer.kueryClient()

    @Test
    fun `value class property wrapping a list maps an empty array to an empty list`() = runTest {
        // when
        val articles: List<Article> = kueryClient.sql {
            +"SELECT '{}'::text[] AS tags UNION ALL SELECT '{a,b}'::text[]"
        }.list()

        // then
        assertThat(articles).containsExactly(Article(Tags(emptyList())), Article(Tags(listOf("a", "b"))))
    }

    @Test
    fun `scalar value class wrapping a list maps an empty array to an empty list`() = runTest {
        // when
        val tags: List<Tags> = kueryClient.sql {
            +"SELECT '{}'::text[] UNION ALL SELECT '{a,b}'::text[]"
        }.list()

        // then
        assertThat(tags).containsExactly(Tags(emptyList()), Tags(listOf("a", "b")))
    }

    @Test
    fun `scalar String joins the elements of an array and maps an empty array to an empty string`() = runTest {
        // when
        val values: List<String> = kueryClient.sql {
            +"SELECT '{}'::text[] UNION ALL SELECT '{a,b}'::text[]"
        }.list()

        // then
        assertThat(values).containsExactly("", "a,b")
    }
}
