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
    implementation("net.jthink:jaudiotagger:3.0.1")
    embeddedAsm("org.ow2.asm:asm:9.10.1")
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
    from("docs") { into("docs") }
    from("licenses") { into("licenses") }
    from("build.gradle.kts", "settings.gradle.kts", "gradle.properties", "gradlew", "gradlew.bat", ".gitignore", "LICENSE", "THIRD_PARTY_NOTICES.md")
    with(readmeFiles)
}

val pluginPackage = tasks.named<Zip>("plugin") {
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
    // Exercise log rotation and symlink boundaries without touching the user's diagnostic files.
    testImplementation("com.google.jimfs:jimfs:1.3.0")
    // Run the offscreen artwork check with native Skia without bundling it in the plugin.
    testRuntimeOnly(composeDesktop)
    // Salt's icon renderer initializes platform dimensions through JNA on Windows.
    testRuntimeOnly("net.java.dev.jna:jna-platform:5.18.1")
}
configurations.testCompileOnly { extendsFrom(configurations.compileOnly.get()) }
val regressionTest = tasks.register<JavaExec>("regressionTest") {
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
