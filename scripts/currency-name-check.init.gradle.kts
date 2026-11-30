// Runs the currency display name checks (issue #1620) without a test source set in build.gradle.kts:
//   ./gradlew -I scripts/currency-name-check.init.gradle.kts currencyNameCheck
// Compiles scripts/CurrencyNameCheck.kt against the plugin's main classes and runs it from the repo
// root. It opens no database.

allprojects {
    pluginManager.withPlugin("org.jetbrains.kotlin.jvm") {
        val sources = tasks.register("currencyNameCheckSources", Sync::class.java) {
            from(rootProject.file("scripts/CurrencyNameCheck.kt"))
            into(layout.buildDirectory.dir("currency-name-check-src"))
        }
        val sourceSets = extensions.getByType(SourceSetContainer::class.java)
        val main = sourceSets.getByName("main")
        val check = sourceSets.create("currencyNameCheck") {
            java.setSrcDirs(listOf(sources))
            resources.setSrcDirs(emptyList<Any>())
            compileClasspath += main.output + main.compileClasspath
            runtimeClasspath += output + compileClasspath
        }
        tasks.register("currencyNameCheck", JavaExec::class.java) {
            group = "verification"
            description = "Runs the currency name checks in scripts/CurrencyNameCheck.kt."
            classpath = check.runtimeClasspath
            mainClass.set("CurrencyNameCheckKt")
            workingDir = rootProject.projectDir
            // Paper API (YamlConfiguration) is Java 25 bytecode, so this check runs on a Java 25 launcher.
            val toolchains = project.extensions.getByType(JavaToolchainService::class.java)
            javaLauncher.set(toolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(25)) })
        }
    }
}
