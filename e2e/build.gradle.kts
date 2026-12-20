plugins {
    alias(libs.plugins.kotlin.jvm)
}

val generatedCobolDir = layout.buildDirectory.dir("generated/cobol/kotlin")
val transpilerRuntime by configurations.creating

dependencies {
    transpilerRuntime(project(":transpiler"))

    testImplementation(project(":runtime"))
    testImplementation(project(":transpiler"))
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

val generateCobolSources by tasks.registering(JavaExec::class) {
    dependsOn(":transpiler:jar")
    classpath = transpilerRuntime
    mainClass.set("kobalt26.transpiler.CobolTranspiler")
    val inputDir = layout.projectDirectory.dir("src/test/resources")
    inputs.dir(inputDir)
    outputs.dir(generatedCobolDir)
    args(
        inputDir.asFile.absolutePath,
        generatedCobolDir.get().asFile.absolutePath,
        "kobalt26.e2e.generated",
    )
}

sourceSets.named("test") {
    kotlin.srcDir(generateCobolSources.map { generatedCobolDir })
}

tasks.named("compileTestKotlin") {
    dependsOn(generateCobolSources)
}

tasks.test {
    useJUnitPlatform()
}
