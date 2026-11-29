// Runs the End Gateway beam checks (issue #1614) without a test source set in build.gradle.kts:
//   ./gradlew -I scripts/end-gateway-beam-check.init.gradle.kts endGatewayBeamCheck
// Compiles scripts/EndGatewayBeamCheck.kt against the plugin's main classes and runs it from the
// repo root.

allprojects {
    pluginManager.withPlugin("org.jetbrains.kotlin.jvm") {
        val sources = tasks.register("endGatewayBeamCheckSources", Sync::class.java) {
            from(rootProject.file("scripts/EndGatewayBeamCheck.kt"))
            into(layout.buildDirectory.dir("end-gateway-beam-check-src"))
        }
        val sourceSets = extensions.getByType(SourceSetContainer::class.java)
        val main = sourceSets.getByName("main")
        val check = sourceSets.create("endGatewayBeamCheck") {
            java.setSrcDirs(listOf(sources))
            resources.setSrcDirs(emptyList<Any>())
            compileClasspath += main.output + main.compileClasspath
            runtimeClasspath += output + compileClasspath
        }
        tasks.register("endGatewayBeamCheck", JavaExec::class.java) {
            group = "verification"
            description = "Runs the End Gateway beam checks in scripts/EndGatewayBeamCheck.kt."
            classpath = check.runtimeClasspath
            mainClass.set("EndGatewayBeamCheckKt")
            workingDir = rootProject.projectDir
        }
    }
}
