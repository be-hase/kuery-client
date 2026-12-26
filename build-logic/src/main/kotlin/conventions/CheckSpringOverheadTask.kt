package conventions

import groovy.json.JsonSlurper
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault

/**
 * Compares the `client=kuery` and `client=spring` runs in a JMH JSON result, writes a Markdown
 * table, and fails when a ratio (kuery / spring) is above its limit.
 */
@DisableCachingByDefault(because = "Benchmark results are different on every run")
abstract class CheckSpringOverheadTask : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val results: RegularFileProperty

    @get:Input
    abstract val title: Property<String>

    @get:Input
    abstract val maxTimeRatio: Property<Double>

    @get:Input
    abstract val maxAllocationRatio: Property<Double>

    /** Limits for single benchmarks, by method name. They replace [maxTimeRatio]. */
    @get:Input
    abstract val maxTimeRatios: MapProperty<String, Double>

    /** Limits for single benchmarks, by method name. They replace [maxAllocationRatio]. */
    @get:Input
    abstract val maxAllocationRatios: MapProperty<String, Double>

    @get:OutputFile
    abstract val report: RegularFileProperty

    private class Score(
        val micros: Double,
        val bytes: Double,
    )

    @TaskAction
    fun check() {
        val scores = readScores()
        if (scores.isEmpty()) throw GradleException("No benchmark results in ${results.get().asFile}")
        val unknown = (maxTimeRatios.get().keys + maxAllocationRatios.get().keys) - scores.keys
        if (unknown.isNotEmpty()) throw GradleException("Limits for benchmarks that did not run: $unknown")

        val failures = mutableListOf<String>()
        val table = StringBuilder()
        table.appendLine("### ${title.get()}").appendLine()
        table.appendLine("| Benchmark | Spring | Kuery Client | Time ratio (limit) | Allocation ratio (limit) |")
        table.appendLine("|---|---:|---:|---:|---:|")
        scores.forEach { (name, byClient) ->
            // A missing side means that the benchmark threw, which JMH reports but does not fail on.
            val kuery = byClient["kuery"] ?: throw GradleException("$name has no kuery result")
            val spring = byClient["spring"] ?: throw GradleException("$name has no spring result")

            fun ratioCell(
                metric: String,
                ratio: Double,
                limit: Double,
            ): String {
                // Written so that a NaN fails too.
                val withinLimit = ratio <= limit
                if (!withinLimit) failures += "$name: $metric ratio %.2f is above %.2f".format(ratio, limit)
                return "${if (withinLimit) "" else "❌ "}%.2f (%.2f)".format(ratio, limit)
            }
            val time = ratioCell(
                "time",
                kuery.micros / spring.micros,
                maxTimeRatios.get()[name] ?: maxTimeRatio.get(),
            )
            val allocation = ratioCell(
                "allocation",
                kuery.bytes / spring.bytes,
                maxAllocationRatios.get()[name] ?: maxAllocationRatio.get(),
            )
            table.appendLine("| $name | ${spring.format()} | ${kuery.format()} | $time | $allocation |")
        }
        report.get().asFile.writeText(table.toString())
        logger.lifecycle(table.toString())
        if (failures.isNotEmpty()) {
            throw GradleException("Too much overhead over Spring:\n" + failures.joinToString("\n") { "- $it" })
        }
    }

    private fun Score.format() = "%.1f µs, %.1f KB".format(micros, bytes / 1024)

    @Suppress("UNCHECKED_CAST")
    private fun readScores(): Map<String, Map<String, Score>> {
        val runs = JsonSlurper().parse(results.get().asFile) as List<Map<String, Any>>
        val scores = sortedMapOf<String, MutableMap<String, Score>>()
        runs.forEach { run ->
            val name = (run["benchmark"] as String).substringAfterLast('.')
            val client = (run["params"] as Map<String, String>).getValue("client")
            val time = run["primaryMetric"] as Map<String, Any>
            // The median over all forks and iterations: one slow iteration does not move it.
            val samples = (time["rawData"] as List<List<Number>>).flatten().map { it.toDouble() }.sorted()
            val metrics = run["secondaryMetrics"] as Map<String, Map<String, Any>>
            val bytes = (metrics.getValue("gc.alloc.rate.norm")["score"] as Number).toDouble()
            scores.getOrPut(name) { mutableMapOf() }[client] = Score(samples[samples.size / 2], bytes)
        }
        return scores
    }
}
