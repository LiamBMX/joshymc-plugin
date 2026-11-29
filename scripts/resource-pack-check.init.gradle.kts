// Runs the Bukkit-free resource pack checks without a test source set in build.gradle.kts:
//   ./gradlew -I scripts/resource-pack-check.init.gradle.kts resourcePackCheck   (issue #1613)
// Compiles scripts/ResourcePackCheck.kt against the plugin's main classes (whose resources hold
// the bundled resourcepack.zip) and runs it from the repo root.

allprojects {
    pluginManager.withPlugin("org.jetbrains.kotlin.jvm") {
        val sources = tasks.register("resourcePackCheckSources", Sync::class.java) {
            from(rootProject.file("scripts/ResourcePackCheck.kt"))
            into(layout.buildDirectory.dir("resource-pack-check-src"))
        }
        val sourceSets = extensions.getByType(SourceSetContainer::class.java)
        val main = sourceSets.getByName("main")
        val check = sourceSets.create("resourcePackCheck") {
            java.setSrcDirs(listOf(sources))
            resources.setSrcDirs(emptyList<Any>())
            compileClasspath += main.output + main.compileClasspath
            runtimeClasspath += output + compileClasspath
        }
        tasks.register("resourcePackCheck", JavaExec::class.java) {
            group = "verification"
            description = "Runs the resource pack checks in scripts/ResourcePackCheck.kt."
            classpath = check.runtimeClasspath
            mainClass.set("ResourcePackCheckKt")
            workingDir = rootProject.projectDir
        }
    }
}
