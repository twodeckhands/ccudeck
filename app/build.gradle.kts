import java.util.Properties

plugins {
	alias(libs.plugins.android.application)
	alias(libs.plugins.kotlin.compose)
}

fun properties(file: File) = Properties().apply { if (file.exists()) file.inputStream().use(::load) }

// The key and its passwords live outside the project; local.properties says where. Without it, releases stay unsigned.
val signing = properties(rootProject.file("local.properties")).getProperty("signing.properties")?.let { properties(file(it)) }

android {
	namespace = "io.github.twodeckhands.ccudeck"
	compileSdk {
		version = release(37) { minorApiLevel = 2 }
	}

	defaultConfig {
		applicationId = "io.github.twodeckhands.ccudeck"
		minSdk = 26
		targetSdk = 37
		versionCode = 2
		versionName = "1.0.1"
	}

	// Google signs the app in the Play Store with another key, so Android could not update one version with the other.
	// With an ID of its own, the Play Store leaves the version from F-Droid or GitHub alone.
	flavorDimensions += "store"
	productFlavors {
		create("fdroid") {
			dimension = "store"
			isDefault = true
		}
		create("play") {
			dimension = "store"
			applicationIdSuffix = ".play"
		}
	}

	val releaseKey = signing?.let {
		signingConfigs.create("release") {
			storeFile = file(it.getProperty("storeFile"))
			storePassword = it.getProperty("storePassword")
			keyAlias = it.getProperty("keyAlias")
			keyPassword = it.getProperty("keyPassword")
		}
	}
	buildTypes {
		release {
			signingConfig = releaseKey
			isMinifyEnabled = true
			isShrinkResources = true
			proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
			// Would differ between builds of the same source, depending on how Git stores it.
			vcsInfo.include = false
		}
	}
	compileOptions {
		sourceCompatibility = JavaVersion.VERSION_17
		targetCompatibility = JavaVersion.VERSION_17
	}
	buildFeatures {
		compose = true
		buildConfig = true
	}
	dependenciesInfo {
		// A block that only Google can read; F-Droid does not accept it.
		includeInApk = false
		includeInBundle = false
	}
	androidResources {
		generateLocaleConfig = true
	}
}

dependencies {
	implementation(platform(libs.compose.bom))
	implementation(libs.compose.ui)
	implementation(libs.compose.material3)
	implementation(libs.activity.compose)
	implementation(libs.lifecycle.viewmodel.compose)
	implementation(libs.lifecycle.runtime.compose)
	implementation(libs.navigation.compose)
	implementation(libs.core.ktx)
	implementation(libs.coroutines.android)
	implementation(libs.okhttp)
	testImplementation(libs.junit)
}
