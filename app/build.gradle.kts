import org.gradle.api.artifacts.component.ModuleComponentIdentifier

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp") version "2.0.21-1.0.27"
}

// The release version, in one place. A published build is tagged "v" + this value.
val releaseVersion = "0.4.0"

android {
    namespace = "com.pocketgit.host"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.pocketgit.host"
        minSdk = 29
        targetSdk = 35
        // Derived from the version, so it only ever moves forward: 0.4.0 is 400, 1.2.3 is 10203.
        versionCode = releaseVersion.split('.').fold(0) { code, part -> code * 100 + part.toInt() }
        versionName = releaseVersion

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
        // The API and the phone console report VERSION_NAME; nothing else may spell the version.
        buildConfig = true
    }
    packaging {
        resources {
            // Netty/BouncyCastle/sshd jars ship duplicate META-INF metadata
            // files. Excluding these (never META-INF/MANIFEST.MF, which would
            // break signed-jar verification) resolves the duplicates.
            // Identical-content metadata duplicated across Netty/BouncyCastle/
            // sshd jars: keep one copy. Never touch META-INF/MANIFEST.MF.
            pickFirsts += setOf(
                "META-INF/INDEX.LIST",
                "META-INF/DEPENDENCIES",
                "META-INF/io.netty.versions.properties",
                "META-INF/versions/9/OSGI-INF/MANIFEST.MF",
            )
            // AGP's defaults drop the top-level LICENSE / NOTICE files that
            // libraries ship inside their jars. Keep them, and concatenate
            // where several jars use the same path. The complete, deduplicated
            // notices live in the licenses.md asset (THIRD_PARTY_NOTICES.md);
            // these are the libraries' own originals.
            excludes -= setOf(
                "/META-INF/LICENSE",
                "/META-INF/LICENSE.txt",
                "/META-INF/NOTICE",
                "/META-INF/NOTICE.txt",
            )
            merges += setOf(
                "META-INF/LICENSE",
                "META-INF/LICENSE.txt",
                "META-INF/NOTICE",
                "META-INF/NOTICE.txt",
            )
            excludes += setOf("META-INF/{AL2.0,LGPL2.1}")
        }
    }
}

tasks.register<Copy>("syncWebAssets") {
    description = "Copies the built Vue SPA (web/dist) into the APK assets."
    doFirst { delete("src/main/assets/web") }
    from("../web/dist")
    into("src/main/assets/web")
    onlyIf { file("../web/dist/index.html").exists() }
}

// THIRD_PARTY_NOTICES.md (scripts/generate_notices.py) is served at
// /licenses.md and shown from the phone console. An APK without it would
// redistribute the bundled libraries without their license notices, so a
// missing file fails the build instead of shipping silently.
val noticesFile = rootProject.file("THIRD_PARTY_NOTICES.md")
val noticesAsset = layout.projectDirectory.file("src/main/assets/licenses.md")
tasks.register("syncNoticesAsset") {
    description = "Copies THIRD_PARTY_NOTICES.md into the APK assets as licenses.md."
    // Not a Copy task: with the file missing, Gradle skips a Copy task as
    // NO-SOURCE and nothing would fail.
    inputs.files(noticesFile)
    outputs.file(noticesAsset)
    doLast {
        if (!noticesFile.isFile) {
            throw GradleException("THIRD_PARTY_NOTICES.md is missing. Run: python3 scripts/generate_notices.py")
        }
        noticesAsset.asFile.parentFile.mkdirs()
        noticesFile.copyTo(noticesAsset.asFile, overwrite = true)
    }
}

// Input for scripts/generate_notices.py: exactly which modules a release APK
// contains. Release is not minified, so releaseRuntimeClasspath is what ships.
tasks.register("noticesDependencies") {
    description = "Writes the release runtime dependency list used by scripts/generate_notices.py."
    val runtime = configurations.getByName("releaseRuntimeClasspath")
    inputs.files(runtime)
    val output = layout.buildDirectory.file("reports/notices/release-runtime.json")
    outputs.file(output)
    doLast {
        fun quoted(value: String) = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
        val rows = runtime.incoming.artifacts.resolvedArtifacts.get()
            .filter { it.file.extension in setOf("jar", "aar") }
            .mapNotNull { artifact -> (artifact.id.componentIdentifier as? ModuleComponentIdentifier)?.let { it to artifact.file } }
            .distinct()
            .sortedWith(compareBy({ it.first.group }, { it.first.module }, { it.first.version }, { it.second.name }))
            .joinToString(",\n") { (id, file) ->
                "  {\"group\": ${quoted(id.group)}, \"name\": ${quoted(id.module)}, " +
                    "\"version\": ${quoted(id.version)}, \"file\": ${quoted(file.absolutePath)}}"
            }
        output.get().asFile.apply {
            parentFile.mkdirs()
            writeText("[\n$rows\n]\n")
        }
    }
}
tasks.named("preBuild") {
    dependsOn("syncWebAssets", "syncNoticesAsset")
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    androidTestImplementation(composeBom)

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.documentfile:documentfile:1.0.1")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.navigation:navigation-compose:2.8.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.4")

    // QR scanning for backup pairing (manual URL+token entry is the fallback)
    implementation("androidx.camera:camera-core:1.4.0")
    implementation("androidx.camera:camera-camera2:1.4.0")
    implementation("androidx.camera:camera-lifecycle:1.4.0")
    implementation("androidx.camera:camera-view:1.4.0")
    implementation("com.google.zxing:core:3.5.3")

    // Persistence
    implementation("androidx.room:room-runtime:2.7.0")
    implementation("androidx.room:room-ktx:2.7.0")
    ksp("androidx.room:room-compiler:2.7.0")

    // Embedded HTTP server
    implementation("io.ktor:ktor-server-core-jvm:3.0.3")
    implementation("io.ktor:ktor-server-cio-jvm:3.0.3")
    implementation("io.ktor:ktor-server-netty-jvm:3.0.3")
    implementation("io.ktor:ktor-server-content-negotiation-jvm:3.0.3")
    implementation("io.ktor:ktor-serialization-kotlinx-json-jvm:3.0.3")
    implementation("io.ktor:ktor-server-status-pages-jvm:3.0.3")
    // Multipart parsing is part of ktor-server-core in Ktor 3.0.
    implementation("io.ktor:ktor-server-call-logging-jvm:3.0.3")

    // Git engine + SSH server + archive upload + self-signed certs
    // JGit 6.x is built for Java 11 and calls API 33-only InputStream methods
    // (readNBytes/readAllBytes) on Android 10-12. 5.13.x is the Java 8 line.
    implementation("org.eclipse.jgit:org.eclipse.jgit:5.13.5.202508271544-r")
    implementation("org.apache.sshd:sshd-core:2.12.1")
    // Optional sshd dependency providing Ed25519 key decoding/signatures.
    implementation("net.i2p.crypto:eddsa:0.3.0")
    implementation("org.apache.commons:commons-compress:1.27.1")
    implementation("org.bouncycastle:bcprov-jdk18on:1.79")
    implementation("org.bouncycastle:bcpkix-jdk18on:1.79")

    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
}
