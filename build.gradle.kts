import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import com.xuncorp.spw.workshop.gradle.PluginPermission

plugins {
    kotlin("jvm") version "2.4.20"
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.20"
    id("org.jetbrains.compose") version "1.13.0-rc01"
    id("com.xuncorp.spw.workshop") version "0.1.0-dev24"
}

group = "io.github.gaboron.amllspw"
val composeDesktop = "org.jetbrains.compose.desktop:desktop:1.13.0-rc01"
val dependencySources = configurations.create("dependencySources") { isTransitive = false }
java { toolchain { languageVersion.set(JavaLanguageVersion.of(25)) } }
kotlin { compilerOptions {
    jvmTarget.set(JvmTarget.JVM_25)
    freeCompilerArgs.add("-jvm-default=no-compatibility")
} }

dependencies {
    compileOnly(kotlin("stdlib"))
    compileOnly("com.github.Moriafly.spw-workshop-api:spw-workshop-api:0.1.0-dev24") { isTransitive = false }
    compileOnly("org.pf4j:pf4j:3.12.0")
    // UI hooks share the host composition and its exact runtime. Never ship another Compose runtime.
    compileOnly(composeDesktop)
    compileOnly("io.github.moriafly:salt-ui:3.1.0-alpha02")
    implementation("net.jthink:jaudiotagger:3.0.1")
    implementation("org.ow2.asm:asm:9.10.1")
    implementation("com.atilika.kuromoji:kuromoji-ipadic:0.9.0")
    // Share the host's Compose/Skia runtime; only ship the glass engine and its shape library.
    implementation("io.github.kyant0:backdrop-desktop:2.0.1") { isTransitive = false }
    implementation("io.github.kyant0:shapes-desktop:1.2.1") { isTransitive = false }
    dependencySources("net.jthink:jaudiotagger:3.0.1:sources")
    dependencySources("io.github.kyant0:backdrop-desktop:2.0.1:sources")
    dependencySources("io.github.kyant0:shapes-desktop:1.2.1:sources")
}

spmod {
    PluginClass = "io.github.gaboron.amllspw.host.AmllPlugin"
    PluginId = "io.github.gaboron.amllspw"
    PluginName = "AMLL into SPW · Rust 审批版"
    PluginProvider = "GaBoron"
    PluginVersion = project.version.toString()
    PluginDescription = "Rust 审批歌词与流光，JVM 负责把表格交给宿主（反例实验）"
    PluginOpenSourceUrl = "https://github.com/GaBoron/AMLL-into-SPW"
    PluginHasConfig = true
    PluginPermissions = listOf(PluginPermission.CLASS_TRANSFORM, PluginPermission.LIBRARY_READ)
}

val rustSource = layout.projectDirectory.dir("native/rust-core")
val rustOutput = layout.buildDirectory.dir("rust-core")
val rustBinary = rustOutput.map { it.file("release/${System.mapLibraryName("amll_native")}") }
val rustCargo = providers.environmentVariable("CARGO").orElse("cargo")
val compileRustCore = tasks.register<Exec>("compileRustCore") {
    group = "build"
    description = "Compile the same-platform Rust cabinet before the JVM courier is packaged"
    workingDir(rustSource.asFile)
    commandLine(rustCargo.get(), "build", "--offline", "--locked", "--release",
        "--target-dir", rustOutput.get().asFile.absolutePath)
    inputs.files(rustSource.file("Cargo.toml"), rustSource.file("Cargo.lock"))
    inputs.dir(rustSource.dir("src"))
    outputs.file(rustBinary)
}

tasks.processResources {
    dependsOn(compileRustCore)
    from(rustBinary) { into("native/amll-rust") }
}

tasks.named<Jar>("jar") {
    val fontsDirectory = layout.projectDirectory.dir("src/main/resources/fonts")
    // Incremental resource output can retain fonts whose source files were removed.
    exclude {
        !it.isDirectory && it.path.startsWith("fonts/") &&
            !fontsDirectory.file(it.path.removePrefix("fonts/")).asFile.isFile
    }
}

val readmeFiles = copySpec {
    from("README.md")
    from("site/assets/logo.svg") { into("site/assets") }
}

val sourceArchive = tasks.register<Zip>("sourceArchive") {
    archiveFileName.set("amll-into-spw-${project.version}-source.zip")
    destinationDirectory.set(layout.buildDirectory.dir("distributions"))
    from("src/main") {
        into("src/main")
        // The installable package already carries both decoder executables.
        exclude("resources/native/ffmpeg/**")
    }
    from("test") { into("test") }
    from("gradle") { into("gradle") }
    from("native/ffmpeg") { into("native/ffmpeg") }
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
    into("source") { from(sourceArchive); from(dependencySources) }
}

// Keep regression checks independent of a host process and a test framework.
kotlin.sourceSets.named("test") { kotlin.setSrcDirs(listOf("test")) }
dependencies {
    testImplementation(kotlin("stdlib"))
    // Run the offscreen artwork check with native Skia without bundling it in the plugin.
    testRuntimeOnly(composeDesktop)
    // Salt's icon renderer initializes platform dimensions through JNA on Windows.
    testRuntimeOnly("net.java.dev.jna:jna-platform:5.18.1")
}
configurations.testCompileOnly { extendsFrom(configurations.compileOnly.get()) }
val regressionTest = tasks.register<JavaExec>("regressionTest") {
    group = "verification"
    description = "Run deterministic regression checks without SPW or network access"
    dependsOn(tasks.testClasses)
    classpath = sourceSets["test"].runtimeClasspath + sourceSets["main"].compileClasspath
    mainClass.set("io.github.gaboron.amllspw.verify.RegressionChecks")
}
tasks.test {
    dependsOn(regressionTest)
    // Assertions execute above; there are no JUnit tests to discover.
    enabled = false
}
