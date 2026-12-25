import java.util.Properties
import com.google.gms.googleservices.GoogleServicesPlugin.MissingGoogleServicesStrategy

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.kotlin.serialization)
  alias(libs.plugins.google.devtools.ksp)
  alias(libs.plugins.secrets)
  alias(libs.plugins.google.services)
  alias(libs.plugins.firebase.crashlytics)
  alias(libs.plugins.firebase.perf)
}

android {
  namespace = "com.example"
  compileSdk { version = release(36) { minorApiLevel = 1 } }

  defaultConfig {
    // Read client configuration from the ignored CI/local .env file, falling back
    // to documented placeholders so lint and unit tests can compile without secrets.
    val appEnv = Properties().apply {
      val envFile = rootProject.file(".env")
      val fallbackFile = rootProject.file(".env.example")
      val source = if (envFile.isFile) envFile else fallbackFile
      if (source.isFile) source.inputStream().use { load(it) }
    }
    fun String.asBuildConfigString(): String =
      "\"" + replace("\\\\", "\\\\\\\\")
        .replace("\"", "\\\"")
        .replace("\\n", "\\\\n") + "\""

    buildConfigField(
      "String",
      "SUPABASE_URL",
      appEnv.getProperty("SUPABASE_URL", "").asBuildConfigString(),
    )
    val admobAppId = appEnv.getProperty("ADMOB_APP_ID", "ca-app-pub-9242121456218968~2628220532").trim()
    val admobNativeUnitId = appEnv.getProperty("ADMOB_NATIVE_AD_UNIT_ID", "ca-app-pub-9242121456218968/2945107277").trim()
    val admobTestMode = appEnv.getProperty("ADMOB_TEST_MODE", "true").toBoolean()

    manifestPlaceholders["ADMOB_APP_ID"] = admobAppId
    buildConfigField("String", "ADMOB_APP_ID", admobAppId.asBuildConfigString())
    buildConfigField("String", "ADMOB_NATIVE_AD_UNIT_ID", admobNativeUnitId.asBuildConfigString())
    buildConfigField("Boolean", "ADMOB_TEST_MODE", admobTestMode.toString())

    buildConfigField(
      "String",
      "SUPABASE_ANON_KEY",
      appEnv.getProperty("SUPABASE_ANON_KEY", "").asBuildConfigString(),
    )

    applicationId = "com.skillect.app"
    minSdk = 24
    targetSdk = 36
    versionCode = 42
    versionName = "2.2.10"

    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
  }

  signingConfigs {
    create("release") {
      val signingFile = rootProject.file("keystore.properties")
      val signingProperties = Properties().apply {
        if (signingFile.exists()) {
          signingFile.inputStream().use { load(it) }
        }
      }
      val keystorePath = System.getenv("KEYSTORE_PATH")
        ?: signingProperties.getProperty("storeFile")
        ?: "my-upload-key.jks"
      storeFile = rootProject.file(keystorePath)
      storePassword = System.getenv("STORE_PASSWORD")
        ?: signingProperties.getProperty("storePassword")
      keyAlias = System.getenv("KEY_ALIAS")
        ?: signingProperties.getProperty("keyAlias")
        ?: "upload"
      keyPassword = System.getenv("KEY_PASSWORD")
        ?: signingProperties.getProperty("keyPassword")
    }
    create("debugConfig") {
      storeFile = file("${rootDir}/debug.keystore")
      storePassword = "android"
      keyAlias = "androiddebugkey"
      keyPassword = "android"
    }
  }

  buildTypes {
    release {
      // Release variants use the owner-supplied production Native Advanced unit.
      // The preReleaseBuild guard still requires explicit ADMOB_TEST_MODE=false in .env.
      buildConfigField("Boolean", "ADMOB_TEST_MODE", "false")
      isCrunchPngs = false
      isMinifyEnabled = false
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      signingConfig = signingConfigs.getByName("release")
    }
    debug {
      // Never serve live ads from local/debug builds.
      buildConfigField("Boolean", "ADMOB_TEST_MODE", "true")
      signingConfig = signingConfigs.getByName("debugConfig")
    }
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
    isCoreLibraryDesugaringEnabled = true
  }
  buildFeatures {
    compose = true
    buildConfig = true
  }
  testOptions { unitTests { isIncludeAndroidResources = true } }
  dependenciesInfo {
    includeInApk = false
    includeInBundle = true
  }
}

secrets {
  propertiesFileName = ".env"
  defaultPropertiesFileName = ".env.example"
  ignoreList.add("KEYSTORE_PATH")
  ignoreList.add("KEY_ALIAS")
  ignoreList.add("STORE_PASSWORD")
  ignoreList.add("KEY_PASSWORD")
  ignoreList.add("SUPABASE_URL")
  ignoreList.add("SUPABASE_ANON_KEY")
  ignoreList.add("ADMOB_APP_ID")
  ignoreList.add("ADMOB_NATIVE_AD_UNIT_ID")
}

googleServices { missingGoogleServicesStrategy = MissingGoogleServicesStrategy.IGNORE }

dependencies {
  coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.4")
  implementation(libs.androidx.activity.compose)
  implementation(libs.androidx.fragment.ktx)
  implementation(platform(libs.androidx.compose.bom))
  implementation(libs.androidx.compose.material.icons.extended)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.splashscreen)
  implementation(libs.androidx.datastore.preferences)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  implementation(libs.androidx.navigation.compose)
  implementation(libs.coil.compose)
  implementation(libs.converter.moshi)
  implementation(platform(libs.firebase.bom))
  implementation(libs.androidx.media3.exoplayer)
  implementation(libs.androidx.media3.transformer)
  implementation(libs.androidx.media3.effect)
  implementation(libs.androidx.media3.ui)
  implementation(libs.firebase.messaging)
  implementation(libs.firebase.analytics)
  implementation(libs.firebase.crashlytics)
  implementation(libs.firebase.perf)
  implementation(libs.google.mobile.ads.nextgen)
  implementation(libs.google.ump)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.kotlinx.coroutines.core)
  implementation(libs.kotlinx.serialization.json)
  implementation(libs.logging.interceptor)
  implementation(libs.moshi.kotlin)
  implementation(libs.okhttp)
  implementation(libs.retrofit)
  testImplementation(libs.androidx.compose.ui.test.junit4)
  testImplementation(libs.androidx.core)
  testImplementation(libs.androidx.junit)
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(libs.robolectric)
  androidTestImplementation(platform(libs.androidx.compose.bom))
  androidTestImplementation(libs.androidx.compose.ui.test.junit4)
  androidTestImplementation(libs.androidx.espresso.core)
  androidTestImplementation(libs.androidx.junit)
  androidTestImplementation(libs.androidx.runner)
  debugImplementation(libs.androidx.compose.ui.test.manifest)
  debugImplementation(libs.androidx.compose.ui.tooling)
  "ksp"(libs.moshi.kotlin.codegen)
}

tasks.configureEach {
  if (name == "preReleaseBuild") {
    doFirst {
      val configFile = rootProject.file(".env")
      check(configFile.isFile) {
        "Release build requires the ignored root .env file with SUPABASE_URL and SUPABASE_ANON_KEY."
      }
      val config = Properties().apply {
        configFile.inputStream().use { load(it) }
      }
      val supabaseUrl = config.getProperty("SUPABASE_URL").orEmpty()
      val supabaseKey = config.getProperty("SUPABASE_ANON_KEY").orEmpty()
      val admobAppId = config.getProperty("ADMOB_APP_ID", "").trim()
      val admobNativeUnitId = config.getProperty("ADMOB_NATIVE_AD_UNIT_ID", "").trim()
      val admobTestMode = config.getProperty("ADMOB_TEST_MODE", "").trim()
      val validAdMobAppId = Regex("^ca-app-pub-[0-9]{16}~[0-9]{10}$").matches(admobAppId)
      val validNativeAdUnitId = Regex("^ca-app-pub-[0-9]{16}/[0-9]{10}$").matches(admobNativeUnitId)
      check(
        admobTestMode.equals("false", ignoreCase = true) &&
          validAdMobAppId &&
          validNativeAdUnitId &&
          admobAppId != "ca-app-pub-3940256099942544~3347511713" &&
          admobNativeUnitId != "ca-app-pub-3940256099942544/2247696110"
      ) {
        "Release build requires valid production AdMob App and native ad unit IDs, and ADMOB_TEST_MODE=false."
      }
      check(
        supabaseUrl.startsWith("https://") &&
          !supabaseUrl.contains("YOUR_PROJECT_REF") &&
          supabaseKey.isNotBlank() &&
          !supabaseKey.contains("YOUR_SUPABASE_ANON_KEY"),
      ) {
        "Release build requires valid SUPABASE_URL and SUPABASE_ANON_KEY values in .env."
      }

      val googleServicesFile = rootProject.file("app/google-services.json")
      val googleServicesJson = if (googleServicesFile.isFile) googleServicesFile.readText() else ""
      check(
        googleServicesJson.contains("\"package_name\": \"com.skillect.app\"") &&
          googleServicesJson.contains("\"project_id\":")
      ) {
        "Release build requires app/google-services.json configured for com.skillect.app."
      }

      val signingPropertiesFile = rootProject.file("keystore.properties")
      val signingProperties = Properties().apply {
        if (signingPropertiesFile.isFile) signingPropertiesFile.inputStream().use { load(it) }
      }
      val signingStorePath = System.getenv("KEYSTORE_PATH")
        ?: signingProperties.getProperty("storeFile")
        ?: "my-upload-key.jks"
      val signingStorePassword = System.getenv("STORE_PASSWORD")
        ?: signingProperties.getProperty("storePassword")
      val signingKeyAlias = System.getenv("KEY_ALIAS")
        ?: signingProperties.getProperty("keyAlias")
        ?: "upload"
      val signingKeyPassword = System.getenv("KEY_PASSWORD")
        ?: signingProperties.getProperty("keyPassword")
      check(
        rootProject.file(signingStorePath).isFile &&
          !signingStorePassword.isNullOrBlank() &&
          !signingKeyAlias.isNullOrBlank() &&
          !signingKeyPassword.isNullOrBlank()
      ) {
        "Release build requires a valid upload keystore and signing credentials via environment or keystore.properties."
      }
    }
  }
}
