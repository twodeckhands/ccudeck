plugins {
	alias(libs.plugins.android.application)
	alias(libs.plugins.kotlin.compose)
}

android {
	namespace = "app.ccudeck"
	compileSdk {
		version = release(37) { minorApiLevel = 2 }
	}

	defaultConfig {
		applicationId = "app.ccudeck"
		minSdk = 26
		targetSdk = 37
		versionCode = 1
		versionName = "0.1.0"
	}
	buildTypes {
		release {
			isMinifyEnabled = true
			isShrinkResources = true
			proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
		}
	}
	compileOptions {
		sourceCompatibility = JavaVersion.VERSION_17
		targetCompatibility = JavaVersion.VERSION_17
	}
	buildFeatures {
		compose = true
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
	implementation(libs.reorderable)
	testImplementation(libs.junit)
}
