// GrapheneOS PdfViewer (github.com/GrapheneOS/PdfViewer, MIT; pdf.js Apache-2.0), as a library inside Post Drive.
// The viewer page (viewer/) is bundled with esbuild into the assets by process_static.js, as upstream does.
import org.apache.tools.ant.taskdefs.condition.Os

plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

android {
    namespace = "app.grapheneos.pdfviewer"
    compileSdk = 37
    defaultConfig {
        minSdk = 26
        consumerProguardFiles("proguard-rules.pro")
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.06.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.0")
    implementation("androidx.core:core-ktx:1.19.0")
    implementation("androidx.navigation:navigation-compose:2.9.8")
    implementation("com.google.android.material:material:1.14.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")
}

fun command(c: String, winExt: String = "cmd"): String = if (Os.isFamily(Os.FAMILY_WINDOWS)) "$c.$winExt" else c

val npmSetup = tasks.register("npmSetup", Exec::class) {
    workingDir = projectDir
    commandLine(command("npm"), "ci", "--ignore-scripts")
    inputs.file("package-lock.json")
    outputs.dir("node_modules")
}

val processStatic = tasks.register("processStatic", Exec::class) {
    workingDir = projectDir
    dependsOn(npmSetup)
    commandLine(command("node", "exe"), "process_static.js")
    inputs.dir("viewer")
    inputs.file("process_static.js")
    outputs.dir("src/main/assets/viewer")
    outputs.dir("src/debug/assets/viewer")
}

tasks.named("preBuild") { dependsOn(processStatic) }
