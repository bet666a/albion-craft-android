plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }

dependencies { implementation("androidx.work:work-runtime-ktx:2.10.0") }

android { namespace = "com.antonslastyon.albioncraft"; compileSdk = 35
 compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
 kotlinOptions { jvmTarget = "17" }
 defaultConfig { applicationId = "com.antonslastyon.albioncraft"; minSdk = 23; targetSdk = 35; versionCode = 13; versionName = "1.4.0" } }
