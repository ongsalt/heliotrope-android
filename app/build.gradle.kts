import java.io.StringReader
import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.compose.compiler)
  alias(libs.plugins.kotlin.serialization)
}

val keystorePropertiesText = providers.fileContents(
  rootProject.layout.projectDirectory.file("keystore.properties"),
).asText.orNull
val keystoreProperties = Properties().apply {
  if (keystorePropertiesText != null) {
    load(StringReader(keystorePropertiesText))
  }
}

fun signingProp(envName: String, propName: String): String? =
  providers.environmentVariable(envName).orNull?.takeIf { it.isNotBlank() }
    ?: keystoreProperties.getProperty(propName)?.takeIf { it.isNotBlank() }

val releaseStorePath = signingProp("KEYSTORE_PATH", "storeFile")
val releaseStorePassword = signingProp("KEYSTORE_PASSWORD", "storePassword")
val releaseKeyAlias = signingProp("KEY_ALIAS", "keyAlias")
val releaseKeyPassword = signingProp("KEY_PASSWORD", "keyPassword") ?: releaseStorePassword
val hasReleaseSigning =
  releaseStorePath != null && releaseStorePassword != null && releaseKeyAlias != null

val resolvedVersionName =
  providers.gradleProperty("versionName").orNull?.takeIf { it.isNotBlank() }
    ?: providers.environmentVariable("VERSION_NAME").orNull?.takeIf { it.isNotBlank() }
    ?: "0.1.0"

val resolvedVersionCode =
  (providers.gradleProperty("versionCode").orNull?.takeIf { it.isNotBlank() }
    ?: providers.environmentVariable("VERSION_CODE").orNull?.takeIf { it.isNotBlank() })
    ?.toIntOrNull()
    ?: 1

android {
  namespace = "lt.ongsa.heliotrope.android"
  ndkVersion = "27.0.12077973"
  compileSdk {
    version = release(37) {
      minorApiLevel = 1
    }
  }
  defaultConfig {
    applicationId = "lt.ongsa.heliotrope.android"
    minSdk = 35
    targetSdk = 37
    versionCode = resolvedVersionCode
    versionName = resolvedVersionName
    ndk {
      abiFilters += "arm64-v8a"
    }
    externalNativeBuild {
      cmake {
        arguments += listOf(
          "-DHARUKA_BUILD_CLI=OFF",
          "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON",
        )
      }
    }
  }

  externalNativeBuild {
    cmake {
      path = file("src/main/cpp/CMakeLists.txt")
      version = "3.22.1"
    }
  }

  signingConfigs {
    if (releaseStorePath != null && releaseStorePassword != null && releaseKeyAlias != null) {
      create("release") {
        storeFile = rootProject.file(releaseStorePath)
        storePassword = releaseStorePassword
        keyAlias = releaseKeyAlias
        keyPassword = releaseKeyPassword
        enableV1Signing = false
        enableV2Signing = true
        enableV3Signing = true
      }
    }
  }

  buildTypes {
    debug {
      applicationIdSuffix = ".debug"
      versionNameSuffix = "-debug"
    }
    release {
      isMinifyEnabled = true
      isShrinkResources = true
      proguardFiles(
        getDefaultProguardFile("proguard-android-optimize.txt"),
        "proguard-rules.pro",
      )
      if (hasReleaseSigning) {
        signingConfig = signingConfigs.getByName("release")
      }
    }
    create("localRelease") {
      initWith(getByName("release"))
      signingConfig = signingConfigs.getByName("debug")
      applicationIdSuffix = ".debug"
      versionNameSuffix = "-local-release"
      matchingFallbacks += listOf("release")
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
    aidl = false
    buildConfig = false
    shaders = false
  }

  packaging {
    jniLibs {
      useLegacyPackaging = true
    }
    resources {
      excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
  }
}

kotlin {
  compilerOptions {
    jvmTarget.set(JvmTarget.JVM_17)
  }
}

dependencies {
  val composeBom = platform(libs.androidx.compose.bom)
  implementation(composeBom)
  androidTestImplementation(composeBom)

  // Core Android dependencies
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.activity.compose)
  implementation(libs.androidx.documentfile)

  // Arch Components
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.viewmodel.compose)

  // Compose
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.material.icons.extended)
  debugImplementation(libs.androidx.compose.ui.tooling)

  // Serialization
  implementation(libs.kotlinx.serialization.json)

  // On-device ML inference (LiteRT GPU + XNNPACK CPU)
  implementation(libs.litert)
  implementation(libs.litert.gpu)

  // Local tests
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)

  // Instrumented tests
  androidTestImplementation(libs.androidx.compose.ui.test.junit4)
  debugImplementation(libs.androidx.compose.ui.test.manifest)
  androidTestImplementation(libs.androidx.test.core)
  androidTestImplementation(libs.androidx.test.ext.junit)
  androidTestImplementation(libs.androidx.test.runner)
  androidTestImplementation(libs.androidx.test.espresso.core)
}
