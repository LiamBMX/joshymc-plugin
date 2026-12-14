// Runs the vote listener security checks (issue #1628) without a test source set in build.gradle.kts:
//   ./gradlew -I scripts/vote-security-check.init.gradle.kts voteSecurityCheck
// Compiles scripts/VoteSecurityCheck.kt against the plugin's main classes and runs it from the repo
// root. It binds its HTTP and Votifier listeners on loopback ports only.

allprojects {
    pluginManager.withPlugin("org.jetbrains.kotlin.jvm") {
        val sources = tasks.register("voteSecurityCheckSources", Sync::class.java) {
            from(rootProject.file("scripts/VoteSecurityCheck.kt"))
            into(layout.buildDirectory.dir("vote-security-check-src"))
        }
        val sourceSets = extensions.getByType(SourceSetContainer::class.java)
        val main = sourceSets.getByName("main")
        val check = sourceSets.create("voteSecurityCheck") {
            java.setSrcDirs(listOf(sources))
            resources.setSrcDirs(emptyList<Any>())
            compileClasspath += main.output + main.compileClasspath
            runtimeClasspath += output + compileClasspath
        }
        tasks.register("voteSecurityCheck", JavaExec::class.java) {
            group = "verification"
            description = "Runs the vote security checks in scripts/VoteSecurityCheck.kt."
            classpath = check.runtimeClasspath
            mainClass.set("VoteSecurityCheckKt")
            workingDir = rootProject.projectDir
        }
    }
}
