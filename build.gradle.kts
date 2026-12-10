import com.xuncorp.spw.workshop.gradle.PluginPermission

plugins {
    java
    id("com.xuncorp.spw.workshop") version "0.1.0-dev24"
}

group = "io.github.gaboron.amllspw"
java { toolchain { languageVersion.set(JavaLanguageVersion.of(25)) } }
dependencies {
    compileOnly("com.github.Moriafly.spw-workshop-api:spw-workshop-api:0.1.0-dev24") { isTransitive = false }
    compileOnly("org.pf4j:pf4j:3.12.0")
}

spmod {
    PluginClass = "io.github.gaboron.amllspw.host.AmllPlugin"
    PluginId = "io.github.gaboron.amllspw"
    PluginName = "AMLL into SPW · 只剩身份证版"
    PluginProvider = "GaBoron"
    PluginVersion = project.version.toString()
    PluginDescription = "JVM 有工牌，Rust 有独立窗口。整活实验。"
    PluginOpenSourceUrl = "https://github.com/GaBoron/AMLL-into-SPW"
    PluginHasConfig = false
    PluginPermissions = listOf(PluginPermission.LIBRARY_READ)
}

val rustSource = layout.projectDirectory.dir("native/rust-core")
val rustOutput = layout.buildDirectory.dir("rust-core")
val rustBinary = rustOutput.map { it.file("release/${System.mapLibraryName("amll_native")}") }
val rustCargo = providers.environmentVariable("CARGO").orElse("cargo")
val compileRustCore = tasks.register<Exec>("compileRustCore") {
    group = "build"
    description = "Compile the same-platform Rust cabinet before the JVM courier is packaged"
    workingDir(rustSource.asFile)
    commandLine(rustCargo.get(), "build", "--locked", "--release",
        "--target-dir", rustOutput.get().asFile.absolutePath)
    inputs.files(rustSource.file("Cargo.toml"), rustSource.file("Cargo.lock"))
    inputs.dir(rustSource.dir("src"))
    inputs.files("src/main/resources/poetry/poems.tsv", "src/main/resources/romanization/jyutping.tsv")
    outputs.file(rustBinary)
}

tasks.processResources {
    dependsOn(compileRustCore)
    from(rustBinary) { into("native/amll-rust") }
}

val readmeFiles = copySpec {
    from("README.md")
    from("site/assets/logo.svg") { into("site/assets") }
}

val sourceArchive = tasks.register<Zip>("sourceArchive") {
    archiveFileName.set("amll-into-spw-${project.version}-source.zip")
    destinationDirectory.set(layout.buildDirectory.dir("distributions"))
    from("src/main") { into("src/main"); exclude("resources/native/ffmpeg/**") }
    from("native/ffmpeg") { into("native/ffmpeg") }
    from("gradle") { into("gradle") }
    from("native/rust-core") { into("native/rust-core"); exclude("target/**") }
    from("docs") { into("docs") }
    from("licenses") { into("licenses") }
    from("build.gradle.kts", "settings.gradle.kts", "gradle.properties", "gradlew", "gradlew.bat", ".gitignore", "LICENSE", "THIRD_PARTY_NOTICES.md")
    with(readmeFiles)
}

tasks.named<Zip>("plugin") {
    dependsOn(sourceArchive)
    archiveFileName.set("amll-into-spw-${project.version}.spmod")
    from("LICENSE", "THIRD_PARTY_NOTICES.md")
    with(readmeFiles)
    into("licenses") { from("licenses") }
    into("source") { from(sourceArchive) }
}
