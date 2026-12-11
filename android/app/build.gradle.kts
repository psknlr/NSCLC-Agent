import java.util.Properties
import javax.inject.Inject

plugins {
    id("com.android.application")
}

val repoRoot: Directory = rootProject.layout.projectDirectory.dir("..")

// The app is versioned with the Python package (nsclc_agent/__init__.py).
// versionCode: 1.5.0 → 1050000 (major·10⁶ + minor·10⁴ + patch·10²), plus
// -Pnsclc.build=1…99 for an app-only rebuild of the same package version.
val packageVersion: String = providers
    .fileContents(repoRoot.file("nsclc_agent/__init__.py")).asText
    .map { Regex("""__version__\s*=\s*"([^"]+)"""").find(it)?.groupValues?.get(1)
        ?: error("__version__ not found in nsclc_agent/__init__.py") }
    .get()
val appVersionCode: Int = packageVersion.split(".").map { part ->
    part.takeWhile(Char::isDigit).toIntOrNull() ?: 0
}.let { v ->
    val build = providers.gradleProperty("nsclc.build").orNull?.toInt() ?: 0
    require(build in 0..99) { "nsclc.build must be 0–99" }
    v.getOrElse(0) { 0 } * 1_000_000 + v.getOrElse(1) { 0 } * 10_000 + v.getOrElse(2) { 0 } * 100 + build
}

// Release signing: android/keystore.properties (see keystore.properties.example)
// or the NSCLC_KEYSTORE* environment variables. Without them the release
// APK and bundle are built unsigned.
val keystoreProperties = Properties().apply {
    val file = rootProject.file("keystore.properties")
    if (file.isFile) file.inputStream().use { load(it) }
}
fun signingValue(property: String, env: String): String? =
    providers.environmentVariable(env).orNull?.takeIf { it.isNotBlank() }
        ?: keystoreProperties.getProperty(property)?.takeIf { it.isNotBlank() }
val releaseKeystore: String? = signingValue("storeFile", "NSCLC_KEYSTORE")

android {
    namespace = "io.github.psknlr.nsclcagent"
    compileSdk = 36

    defaultConfig {
        // Permanent once published to a store: keep it unless you have not shipped yet.
        applicationId = "io.github.psknlr.nsclcagent"
        minSdk = 26
        targetSdk = 36
        versionCode = appVersionCode
        versionName = packageVersion
    }

    signingConfigs {
        create("release") {
            if (releaseKeystore != null) {
                storeFile = rootProject.file(releaseKeystore)
                storePassword = signingValue("storePassword", "NSCLC_KEYSTORE_PASSWORD")
                keyAlias = signingValue("keyAlias", "NSCLC_KEY_ALIAS")
                keyPassword = signingValue("keyPassword", "NSCLC_KEY_PASSWORD")
            }
            // v2 is what Android 8+ checks; v1 for app stores and tools that
            // still read JAR signatures, v3 so the key can be rotated later.
            enableV1Signing = true
            enableV2Signing = true
            enableV3Signing = true
        }
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = false
            signingConfig = if (releaseKeystore != null) signingConfigs.getByName("release") else null
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    dependenciesInfo {
        includeInApk = false    // read only by Google Play, from the bundle
        includeInBundle = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    lint {
        abortOnError = true
        checkReleaseBuilds = true
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}

/**
 * The web app and the Pyodide runtime, assembled by android/prepare_web.py
 * into OUT/www — the APK's assets/www, served by AssetServer.
 */
abstract class PrepareWebAssets : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val script: RegularFileProperty

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection

    @get:Input
    abstract val python: Property<String>

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @get:Inject
    abstract val exec: ExecOperations

    @TaskAction
    fun prepare() {
        exec.exec {
            commandLine(python.get(), script.get().asFile.absolutePath,
                "--out", outputDir.get().asFile.absolutePath)
        }
    }
}

val defaultPython = if (System.getProperty("os.name").startsWith("Windows")) "python" else "python3"

androidComponents {
    onVariants { variant ->
        val name = variant.name.replaceFirstChar(Char::uppercase)
        val prepare = tasks.register<PrepareWebAssets>("prepare${name}WebAssets") {
            description = "Bundles the web app and Pyodide into the $name assets."
            script.set(rootProject.layout.projectDirectory.file("prepare_web.py"))
            sources.from(fileTree(repoRoot.dir("web")) { exclude("**/__pycache__/**") })
            sources.from(fileTree(repoRoot.dir("nsclc_agent")) { exclude("**/__pycache__/**") })
            python.set(providers.gradleProperty("nsclc.python").orElse(defaultPython))
        }
        variant.sources.assets?.addGeneratedSourceDirectory(prepare, PrepareWebAssets::outputDir)
    }
}
