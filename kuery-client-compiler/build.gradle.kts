plugins {
    id("conventions.preset.base")
    id("conventions.maven-publish")
    id("conventions.functional-test-publish")
    id("conventions.kover")
}

description = "Compiler plugin for the Kuery client."

dependencies {
    implementation(kotlin("compiler-embeddable"))
    // Used by the opt-in SQL syntax check. Kept as a plain dependency (not shaded): the compiler
    // plugin classpath is isolated from the user's compile/runtime classpath, so it cannot leak
    // into user code.
    implementation(libs.jsqlparser)
    testImplementation(libs.kotlin.compile.testing)
    testImplementation(projects.kueryClientCore)
}

kover {
    currentProject {
        instrumentation {
            // The tests run the Kotlin compiler in-process (kotlin-compile-testing). Instrumenting
            // it adds a synthetic coverage field to classes such as KtNodeTypes, which Kotlin 2.5's
            // PsiTokenUtils reflects over expecting only IElementType fields, so every compilation
            // fails with an INTERNAL_ERROR. Only this module's own classes need coverage anyway.
            excludedClasses.add("org.jetbrains.kotlin.*")
        }
    }
}
