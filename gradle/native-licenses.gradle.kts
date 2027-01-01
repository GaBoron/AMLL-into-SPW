import groovy.json.JsonSlurper
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

// Collect the actual locked, target-specific dependency graph from Cargo's local
// registry. No separate list of transitive dependencies to maintain.
val engineDir = layout.projectDirectory.dir("native/core")
val nativeNotices = layout.buildDirectory.file("generated/notices/rust.zip")
val includeLinux = providers.gradleProperty("bundleLinuxX64").isPresent
val rustVersion = providers.exec {
    workingDir(engineDir)
    commandLine("rustc", "-vV")
}.standardOutput.asText
val metadata = providers.exec {
    workingDir(engineDir)
    val host = rustVersion.get().lineSequence().first { it.startsWith("host: ") }.substringAfter("host: ")
    commandLine("cargo", "metadata", "--locked", "--offline", "--format-version", "1", "--filter-platform", host)
    if (includeLinux) args("--filter-platform", "x86_64-unknown-linux-gnu")
}.standardOutput.asText

tasks.register("rustNotices") {
    dependsOn("buildEngine")
    if (includeLinux) dependsOn("buildLinuxEngine")
    inputs.files(engineDir.file("Cargo.toml"), engineDir.file("Cargo.lock"))
    inputs.files(fileTree(engineDir.dir("vendor")) {
        include("**/Cargo.toml", "**/LICENSE*", "**/LICENCE*", "**/NOTICE*", "**/COPYING*", "**/AUTHORS*", "**/licenses/**")
    })
    inputs.property("compiler", rustVersion)
    inputs.property("bundleLinuxX64", includeLinux)
    outputs.file(nativeNotices)
    doLast {
        val graph = JsonSlurper().parseText(metadata.get()) as Map<*, *>
        val workspaceMembers = (graph["workspace_members"] as List<*>).toSet()
        val packages = (graph["packages"] as List<*>).filterIsInstance<Map<*, *>>().filter {
            it["id"] !in workspaceMembers
        }
        val repoRoot = layout.projectDirectory.asFile
        val destination = nativeNotices.get().asFile
        destination.parentFile.mkdirs()
        ZipOutputStream(destination.outputStream().buffered()).use { zip ->
            fun add(name: String, bytes: ByteArray) {
                zip.putNextEntry(ZipEntry(name).apply { time = 0 })
                zip.write(bytes)
                zip.closeEntry()
            }
            val index = StringBuilder("Crate\tVersion\tLicense\tSource\n")
            for (entry in packages) {
                val crate = entry["name"]
                val version = entry["version"]
                val dir = File(entry["manifest_path"] as String).parentFile
                val source = if (entry["source"] != null) {
                    "https://crates.io/crates/$crate/$version"
                } else {
                    "vendored:${dir.relativeTo(repoRoot).invariantSeparatorsPath}"
                }
                index.appendLine("$crate\t$version\t${entry["license"]}\t$source")
                val notices = dir.listFiles().orEmpty().filter {
                    it.name.matches(Regex("(?i)(license|licence|notice|copying|authors).*"))
                }
                for (notice in notices) {
                    for (file in notice.walkTopDown().filter(File::isFile)) {
                        add("$crate-$version/${file.relativeTo(dir).invariantSeparatorsPath}", file.readBytes())
                    }
                }
            }
            add("dependencies.tsv", index.toString().toByteArray())
        }
    }
}
