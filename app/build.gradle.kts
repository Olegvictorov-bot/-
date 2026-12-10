1| plugins {
2|     id("com.android.application")
3|     id("org.jetbrains.kotlin.android")
4|     id("org.jetbrains.kotlin.plugin.compose")
5|     id("com.google.devtools.ksp")
6| }
7| android {
8|     namespace = "ru.metrolog.scanner"
9|     compileSdk = 35
10|     defaultConfig {
11|         applicationId = "ru.metrolog.scanner"
12|         minSdk = 26
13|         targetSdk = 35
14|         versionCode = 1
15|         versionName = "1.0.0"
16|         testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
17|     }
18|     buildTypes {
19|         release { isMinifyEnabled = true; isShrinkResources = true; proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro") }
20|         debug { isMinifyEnabled = false }
21|     }
22|     compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
23|     kotlinOptions { jvmTarget = "17" }
24|     buildFeatures { compose = true }
25| }
26| dependencies {
27|     implementation("androidx.core:core-ktx:1.15.0")
28|     implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
29|     implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
30|     implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
31|     implementation("androidx.activity:activity-compose:1.9.3")
32|     implementation(platform("androidx.compose:compose-bom:2024.11.00"))
33|     implementation("androidx.compose.ui:ui")
34|     implementation("androidx.compose.ui:ui-graphics")
35|     implementation("androidx.compose.ui:ui-tooling-preview")
36|     implementation("androidx.compose.material3:material3")
37|     implementation("androidx.compose.material:material-icons-extended")
38|     implementation("androidx.navigation:navigation-compose:2.8.4")
39|     implementation("androidx.camera:camera-core:1.4.0")
40|     implementation("androidx.camera:camera-camera2:1.4.0")
41|     implementation("androidx.camera:camera-lifecycle:1.4.0")
42|     implementation("androidx.camera:camera-view:1.4.0")
43|     implementation("com.google.mlkit:text-recognition:16.0.1")
44|     implementation("com.google.mlkit:barcode-scanning:17.3.0")
45|     implementation("com.google.mlkit:image-labeling:17.0.9")
46|     implementation("io.coil-kt:coil-compose:2.7.0")
47|     implementation("androidx.exifinterface:exifinterface:1.3.7")
48|     implementation("androidx.room:room-runtime:2.6.1")
49|     implementation("androidx.room:room-ktx:2.6.1")
50|     ksp("androidx.room:room-compiler:2.6.1")
51|     implementation("com.squareup.retrofit2:retrofit:2.11.0")
52|     implementation("com.squareup.retrofit2:converter-gson:2.11.0")
53|     implementation("com.squareup.okhttp3:okhttp:4.12.0")
54|     implementation("com.squareup.okhttp3:logging-interceptor:4.12.0")
55|     implementation("androidx.work:work-runtime-ktx:2.10.0")
56|     implementation("androidx.security:security-crypto:1.1.0-alpha06")
57|     implementation("cz.adaptech.tesseract4android:tesseract4android:4.9.0")
58| }
59| 