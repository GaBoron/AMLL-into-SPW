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
val embeddedGson = configurations.create("embeddedGson") {
    isCanBeConsumed = false
    isTransitive = false
}
configurations.compileOnly { extendsFrom(embeddedGson) }
val dependencySources = configurations.create("dependencySources") { isTransitive = false }
val embeddedAsm = configurations.create("embeddedAsm") {
    isCanBeConsumed = false
    isTransitive = false
}
configurations.compileOnly { extendsFrom(embeddedAsm) }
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
    compileOnly("net.java.dev.jna:jna-platform:5.18.1")
    embeddedGson("com.google.code.gson:gson:2.13.2")
    embeddedAsm("org.ow2.asm:asm:9.10.1")
    // Share the host's Compose/Skia runtime; only ship the glass engine and its shape library.
    implementation("io.github.kyant0:backdrop-desktop:2.0.1") { isTransitive = false }
    implementation("io.github.kyant0:shapes-desktop:1.2.1") { isTransitive = false }
    dependencySources("io.github.kyant0:backdrop-desktop:2.0.1:sources")
    dependencySources("io.github.kyant0:shapes-desktop:1.2.1:sources")
}

spmod {
    PluginClass = "io.github.gaboron.amllspw.host.AmllPlugin"
    PluginId = "io.github.gaboron.amllspw"
    PluginName = "AMLL into SPW"
    PluginProvider = "GaBoron"
    PluginVersion = project.version.toString()
    PluginDescription = "在 SPW 原生播放界面呈现 TTML 动态歌词"
    PluginOpenSourceUrl = "https://github.com/GaBoron/AMLL-into-SPW"
    PluginHasConfig = true
    PluginPermissions = listOf(PluginPermission.CLASS_TRANSFORM, PluginPermission.LIBRARY_READ)
}

tasks.named<Jar>("jar") {
    val fontsDirectory = layout.projectDirectory.dir("src/main/resources/fonts")
    // Incremental resource output can retain fonts whose source files were removed.
    exclude {
        !it.isDirectory && it.path.startsWith("fonts/") &&
            !fontsDirectory.file(it.path.removePrefix("fonts/")).asFile.isFile
    }
}

// Share the website's lyric bands, without the app tile, in the monochrome card footer.
tasks.processResources {
    from("site/assets/logo.svg") {
        into("player")
        rename { "amll_mark.svg" }
        filter { line: String ->
            if (line.trimStart().startsWith("<rect ")) null
            else line.replace(Regex("#[0-9A-Fa-f]{6}"), "currentColor")
        }
    }
}

val readmeFiles = copySpec {
    from("README.md")
    from("site/assets/logo.svg") { into("site/assets") }
}

val engine = layout.projectDirectory.dir("native/core")
val nativePlatform = when {
    System.getProperty("os.name").startsWith("Windows") -> "windows"
    System.getProperty("os.name") == "Linux" -> "linux"
    else -> error("Unsupported SPW platform")
} + "-" + when (System.getProperty("os.arch")) {
    "amd64", "x86_64" -> "x64"
    "aarch64", "arm64" -> "arm64"
    else -> error("Unsupported SPW architecture")
}
val engineLibrary = engine.file("target/release/" + System.mapLibraryName("amll_core"))
val buildEngine = tasks.register<Exec>("buildEngine") {
    workingDir(engine)
    commandLine("cargo", "build", "--locked", "--release")
    environment("CARGO_TARGET_DIR", engine.dir("target").asFile)
    // Let Cargo check its full graph including toolchain and build environment.
}
// Keep local builds native-only. The release archive ships both x64 libraries.
val bundleLinuxX64 = providers.gradleProperty("bundleLinuxX64").isPresent
if (bundleLinuxX64) {
    require(nativePlatform == "windows-x64") { "Build the dual-platform plugin on Windows x64" }
    tasks.register<Exec>("buildLinuxEngine") {
        dependsOn(buildEngine)
        workingDir(engine)
        commandLine("cargo", "zigbuild", "--locked", "--release", "--target", "x86_64-unknown-linux-gnu.2.17")
        environment("CARGO_TARGET_DIR", engine.dir("target").asFile)
    }
}
tasks.processResources {
    dependsOn(buildEngine)
    exclude("poetry/poems.tsv", "romanization/jyutping.tsv")
    from(engineLibrary) { into("native/core/$nativePlatform") }
    // The Workshop class loader can expose only classes/ during initialization.
    from(embeddedGson.elements.map { files -> files.map { zipTree(it.asFile) } }) {
        include("com/google/gson/**/*.class")
    }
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
    from(engine) {
        include("Cargo.toml", "Cargo.lock", "src/**", "vendor/**")
        into("native/core")
    }
    from("docs") { into("docs") }
    from("licenses") { into("licenses") }
    from("build.gradle.kts", "settings.gradle.kts", "gradle.properties", "gradlew", "gradlew.bat", ".gitignore", "LICENSE", "THIRD_PARTY_NOTICES.md")
    with(readmeFiles)
}

apply(from = "gradle/native-licenses.gradle.kts")

val pluginPackage = tasks.named<Zip>("plugin") {
    dependsOn("rustNotices")
    if (bundleLinuxX64) {
        dependsOn("buildLinuxEngine")
        from(engine.file("target/x86_64-unknown-linux-gnu/release/libamll_core.so")) {
            into("classes/native/core/linux-x64")
        }
    }
    from(layout.buildDirectory.file("generated/notices/rust.zip")) { into("licenses") }
    dependsOn(sourceArchive)
    archiveFileName.set("amll-into-spw-${project.version}.spmod")
    // Startup must discover the host hooks even when SPW cannot load the separate ASM JAR.
    from(embeddedAsm.elements.map { zipTree(it.single().asFile) }) {
        into("classes")
        include("org/objectweb/asm/**")
    }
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
val nativeTests = tasks.register<Exec>("nativeTests") {
    group = "verification"
    workingDir(engine)
    commandLine("cargo", "test", "--locked", "--release")
    if (providers.environmentVariable("AMLL_COVER_FIXTURE_DIR").isPresent) args("--", "--include-ignored")
    environment("CARGO_TARGET_DIR", engine.dir("target").asFile)
    mustRunAfter(buildEngine)
}

val regressionTest = tasks.register<JavaExec>("regressionTest") {
    dependsOn(nativeTests)
    providers.environmentVariable("AMLL_TEST_OUTPUT").orNull?.let { systemProperty("java.io.tmpdir", it) }
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    group = "verification"
    description = "Run deterministic regression checks without SPW or network access"
    dependsOn(tasks.testClasses, pluginPackage)
    args(pluginPackage.get().archiveFile.get().asFile)
    classpath = sourceSets["test"].runtimeClasspath + sourceSets["main"].compileClasspath
    mainClass.set("io.github.gaboron.amllspw.verify.RegressionChecks")
}
tasks.test {
    dependsOn(regressionTest)
    // Assertions execute above; there are no JUnit tests to discover.
    enabled = false
}

val hookVersion = providers.gradleProperty("spwHookHelperVersion").orNull?.trim()
    ?.takeIf { it.isNotEmpty() }
    ?: error("Missing spwHookHelperVersion in gradle.properties")
val embeddedHooks = configurations.create("embeddedHooks") {
    isCanBeConsumed = false
    isTransitive = false
}
dependencies.add(embeddedHooks.name, "io.github.gaboron:spw-hook-helper:$hookVersion")
configurations.compileOnly { extendsFrom(embeddedHooks) }
configurations.testImplementation { extendsFrom(embeddedHooks) }

val verifyEmbeddedHooks = tasks.register("verifyEmbeddedHooks") {
    val expected = "spw-hook-helper-$hookVersion.jar"
    val jars = embeddedHooks.elements
    inputs.files(jars)
    doLast {
        val jar = jars.get().single().asFile
        check(jar.name == expected) {
            "SPW Hook Helper version mismatch: expected $expected from gradle.properties, got ${jar.name} ($jar)"
        }
    }
}
tasks.named("compileKotlin") { dependsOn(verifyEmbeddedHooks) }

tasks.named<Zip>("plugin") {
    into("classes") {
        from(embeddedHooks.elements.map { files ->
            val jar = files.single().asFile
            check(jar.name == "spw-hook-helper-$hookVersion.jar") { "Unexpected SPW Hook Helper: $jar" }
            zipTree(jar)
        })
        include("io/github/gaboron/spwhooks/**", "META-INF/spw-hook-helper.kotlin_module")
    }
}
