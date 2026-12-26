package conventions

plugins {
    kotlin("jvm")
    id("conventions.jmh")
}

// Runs the module's SpringOverheadBenchmark without the `jmh` task: the check needs more forks than
// the quick directional runs configured in conventions.jmh, and it must not run the other benchmarks.
val springOverheadBenchmark = tasks.register<JavaExec>("springOverheadBenchmark") {
    group = "benchmark"
    description = "Measures this client against the Spring client it is built on."

    val results = layout.buildDirectory.file("results/spring-overhead/results.json")
    outputs.file(results)
    // Measure again whenever asked: scores depend on the machine and its load.
    outputs.upToDateWhen { false }
    // Two benchmark runs at the same time would disturb each other.
    usesService(gradle.sharedServices.registerIfAbsent("springOverheadLock", BenchmarkLock::class) {
        maxParallelUsages = 1
    })

    // Not the JMH jar: Spring finds its dialects through META-INF/spring.factories, and only one of
    // the files with that name is visible in a merged jar.
    classpath(
        tasks.named("jmhCompileGeneratedClasses"),
        tasks.named("jmhRunBytecodeGenerator"),
        sourceSets["jmh"].runtimeClasspath,
    )
    mainClass = "org.openjdk.jmh.Main"
    javaLauncher = javaToolchains.launcherFor(java.toolchain)
    args(
        "SpringOverheadBenchmark",
        "-f", "3", "-wi", "3", "-w", "1s", "-i", "3", "-r", "1s",
        "-prof", "gc",
        "-foe", "true",
        "-rf", "json", "-rff", results.get().asFile.path,
    )
}

tasks.register<CheckSpringOverheadTask>("checkSpringOverhead") {
    group = "verification"
    description = "Fails when this client costs too much more than the Spring client it is built on."

    results = layout.file(springOverheadBenchmark.map { it.outputs.files.singleFile })
    title = project.name
    report = layout.buildDirectory.file("reports/spring-overhead/report.md")
}
