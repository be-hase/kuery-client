plugins {
    id("conventions.preset.base")
    id("conventions.public-api")
    id("conventions.maven-publish")
    id("conventions.jmh")
    id("conventions.spring-overhead")
    id("conventions.kover")
}

description = "Kuery client implementation using spring-data-jdbc."

dependencies {
    api(projects.kueryClientCore)

    api(libs.spring.data.jdbc)

    implementation(projects.kueryClientSpringDataCommon)

    // The JDBC mapper adapter still invokes Kotlin primary constructors directly.
    implementation(kotlin("reflect"))

    testImplementation(projects.kueryClientSpringDataTesting)
    testImplementation(platform(libs.spring.boot.bom))
    testImplementation("com.h2database:h2")
    testImplementation("com.mysql:mysql-connector-j")
    testImplementation("org.postgresql:postgresql")
    testImplementation("org.testcontainers:testcontainers-mysql")
    testImplementation("org.testcontainers:testcontainers-postgresql")
    testImplementation(libs.micrometer.observation.test)
    testImplementation(libs.kotlin.coroutines.test)

    kotlinCompilerPluginClasspath(projects.kueryClientCompiler)

    jmhImplementation(platform(libs.spring.boot.bom))
    jmhImplementation("com.h2database:h2")
}

tasks.checkSpringOverhead {
    maxTimeRatio = 1.5
    maxAllocationRatio = 1.2
    // Spring cannot map value classes, so the spring side reads plain types. Boxing the values and
    // calling the constructor through Kotlin reflection is extra work.
    maxTimeRatios = mapOf("valueClassColumns" to 2.0)
    maxAllocationRatios = mapOf(
        "valueClassColumns" to 1.6,
        // The spring side reads plain strings, so the conversion itself is extra.
        "convertedColumns" to 1.3,
        // Building the SQL costs about 1 KB per query, which only shows next to a single row.
        "singleRow" to 1.4,
    )
}
