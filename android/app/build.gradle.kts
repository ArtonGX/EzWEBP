import java.util.Properties

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.compose.compiler)
  alias(libs.plugins.kotlin.serialization)
}

val syncChangelog by tasks.registering(Copy::class) {
  from(rootProject.layout.projectDirectory.file("../CHANGELOG.md"))
  into(layout.projectDirectory.dir("src/main/assets"))
}

tasks.named("preBuild") {
  dependsOn(syncChangelog)
}

android {
  namespace = "com.artongx.ezwebp"
  compileSdk = 37
  defaultConfig {
    applicationId = "com.artongx.ezwebp"
    minSdk = 28
    targetSdk = 37
    versionCode = 10403
    versionName = "1.4.3"
    buildConfigField("String", "GITHUB_REPO", "\"ArtonGX/EzWEBP\"")
  }

  signingConfigs {
    val envKeystorePath = System.getenv("EZWEBP_KEYSTORE_PATH")
    val localPropsFile = File(System.getProperty("user.home"), ".ezwebp-signing/signing.properties")
    val localProps = Properties().apply {
      if (localPropsFile.exists()) {
        localPropsFile.inputStream().use { load(it) }
      }
    }
    val resolvedPath = envKeystorePath?.takeIf { it.isNotBlank() }
      ?: localProps.getProperty("storeFile")?.takeIf { it.isNotBlank() }

    if (!resolvedPath.isNullOrBlank() && file(resolvedPath).exists()) {
      create("releaseSigned") {
        storeFile = file(resolvedPath)
        storePassword = System.getenv("EZWEBP_KEYSTORE_PASSWORD")?.takeIf { it.isNotBlank() }
          ?: localProps.getProperty("storePassword")
        keyAlias = System.getenv("EZWEBP_KEY_ALIAS")?.takeIf { it.isNotBlank() }
          ?: localProps.getProperty("keyAlias")
        keyPassword = System.getenv("EZWEBP_KEY_PASSWORD")?.takeIf { it.isNotBlank() }
          ?: localProps.getProperty("keyPassword")
      }
    }
  }

  buildTypes {
    release {
      isMinifyEnabled = false
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      signingConfig = signingConfigs.findByName("releaseSigned") ?: signingConfigs.getByName("debug")
    }
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
  }
  buildFeatures {
    compose = true
    aidl = false
    buildConfig = true
    shaders = false
  }

  packaging {
    resources {
      excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
  }

  testOptions {
    unitTests.isReturnDefaultValues = true
  }
}

kotlin {
  jvmToolchain(17)
}

dependencies {
  val composeBom = platform(libs.androidx.compose.bom)
  implementation(composeBom)
  androidTestImplementation(composeBom)

  // Core Android dependencies
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.activity.compose)

  // Arch Components
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.viewmodel.compose)

  // Compose
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.material.icons.extended)

  // Networking, Coroutines & Animated Media
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.okhttp)
  implementation(libs.coil.compose)
  implementation(libs.coil.gif)

  // Tooling
  debugImplementation(libs.androidx.compose.ui.tooling)
  // Instrumented tests
  androidTestImplementation(libs.androidx.compose.ui.test.junit4)
  debugImplementation(libs.androidx.compose.ui.test.manifest)

  // Local tests: jUnit, coroutines, org.json
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(libs.org.json)

  // Instrumented tests: jUnit rules and runners
  androidTestImplementation(libs.androidx.test.core)
  androidTestImplementation(libs.androidx.test.ext.junit)
  androidTestImplementation(libs.androidx.test.runner)
  androidTestImplementation(libs.androidx.test.espresso.core)
}
