import javax.inject.Inject

// Sürüm: `-PappVersion=1.2.3` (yayın iş akışı etiketten verir); versionCode DroidServer'daki gibi türetilir.
val appVersion: String = providers.gradleProperty("appVersion").orNull ?: "0.3.0"

fun versionCodeOf(version: String): Int {
    val m = Regex("""^(\d+)\.(\d+)\.(\d+)(?:-[A-Za-z]*\.?(\d+)?)?$""").matchEntire(version)
        ?: error("Geçersiz sürüm: $version (beklenen 1.2.3 veya 1.3.0-beta.1)")
    val (major, minor, patch) = m.destructured.toList().take(3).map { it.toInt() }
    require(minor < 100 && patch < 100) { "Alt sürüm ve yama 100'den küçük olmalı: $version" }
    val pre = m.groupValues[4]
    val suffix = if ('-' !in version) 99 else (pre.toIntOrNull() ?: 0).coerceAtMost(98)
    return ((major * 100 + minor) * 100 + patch) * 100 + suffix
}

// Yayın imzası ortam değişkenlerinden (GitHub Actions secrets). DroidServer'la AYNI anahtar olmalı: DroidServer yalnızca
// kendi imzasını taşıyan Runner'a bağlanır, Runner da yalnızca aynı imzalı DroidServer'a hizmet verir.
val releaseKeystore: String? = System.getenv("ANDROID_KEYSTORE_FILE")

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

/**
 * Container çalıştırıcısı PRoot (Faz 26): Termux sürümü + DroidServer ağ eklentisi, NDK ile kaynaktan derlenir
 * (`native/build-proot.sh`; kaynaklar sabit sürüm ve sha256'yla). Çıktı APK'ya `lib*.so` olarak girer, kurulumda
 * uygulamanın kitaplık klasörüne açılır ve oradan çalıştırılır.
 */
abstract class BuildProot : DefaultTask() {
    @get:InputFiles
    abstract val sources: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @get:Inject
    abstract val exec: ExecOperations

    @TaskAction
    fun build() {
        val out = outputDir.get().asFile
        out.deleteRecursively()
        exec.exec { commandLine(sources.files.first { it.name == "build-proot.sh" }.absolutePath, out.absolutePath) }
    }
}

val buildProot = tasks.register<BuildProot>("buildProot") {
    sources.from(rootProject.files("native/build-proot.sh", "native/ds-net.patch", "native/talloc-replace.h"))
    outputDir.set(layout.buildDirectory.dir("generated/proot/jniLibs"))
}

androidComponents {
    onVariants { variant ->
        variant.sources.jniLibs?.addGeneratedSourceDirectory(buildProot, BuildProot::outputDir)
    }
}

android {
    namespace = "com.plyg.droidserver.runner"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.plyg.droidserver.runner"
        minSdk = 26
        // BİLİNÇLİ SEÇİM: targetSdk 28. Runner Play'de yer almaz; container çalıştırıcı (Faz 26) uygulama klasöründen
        // program çalıştırabilmek için buna ihtiyaç duyar (DroidServer'ın GitHub sürümüyle aynı gerekçe).
        @Suppress("ExpiredTargetSdkVersion", "OldTargetApi")
        targetSdk = 28
        versionCode = versionCodeOf(appVersion)
        versionName = appVersion
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // PRoot yalnızca arm64 için derlenir (bkz. BuildProot). ABI süzülmez: diğer telefonlarda da kurulur, SMS çalışır,
        // container seçeneği görünmez (Runner.containers()).
    }

    // PRoot ve yükleyicisi kurulumda diske açılmalı: süreç olarak çalıştırılırlar.
    packaging { jniLibs { useLegacyPackaging = true } }

    signingConfigs {
        if (releaseKeystore != null) {
            create("release") {
                storeFile = file(releaseKeystore)
                storePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("ANDROID_KEY_ALIAS")
                keyPassword = System.getenv("ANDROID_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        // Debug, gerçek Runner'ın yanına ayrı uygulama olarak kurulur; debug DroidServer buna bağlanır (ikisi de debug
        // anahtarıyla imzalı).
        debug { applicationIdSuffix = ".debug" }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            if (releaseKeystore != null) signingConfig = signingConfigs.getByName("release")
            vcsInfo.include = false
        }
    }

    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        aidl = true
        buildConfig = true
    }

    lint {
        // targetSdk 28 bilinçli (yukarıda); Play'e gönderilmez.
        disable += setOf("ExpiredTargetSdkVersion", "OldTargetApi")
        // Sürümler DroidServer'la birlikte güncellenir.
        disable += setOf("AndroidGradlePluginVersion", "GradleDependency", "NewerVersionAvailable")
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
}
