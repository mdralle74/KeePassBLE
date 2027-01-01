plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android { namespace = "de.example.keepassble"; compileSdk = 34
 defaultConfig { applicationId = "de.example.keepassble"; minSdk = 26; targetSdk = 34; versionCode = 1; versionName = "0.1" }
 compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
 kotlinOptions { jvmTarget = "17" }
 packaging {
  resources {
   pickFirsts += "META-INF/LICENSE.md"
   pickFirsts += "META-INF/versions/9/OSGI-INF/MANIFEST.MF"
  }
 }
}

dependencies {
 implementation("androidx.biometric:biometric:1.1.0")
 implementation("org.linguafranca.pwdb:KeePassJava2.kdbx.database:3.1.0")
 implementation("org.apache.geronimo.specs:geronimo-stax-api_1.2_spec:1.2")
 testImplementation("junit:junit:4.13.2")
}

val copyDebugApkToRoot = tasks.register<Copy>("copyDebugApkToRoot") {
 from(layout.buildDirectory.file("outputs/apk/debug/app-debug.apk"))
 into(rootProject.layout.projectDirectory.dir("apk"))
 rename { "KeePasBLE.apk" }
}

tasks.configureEach {
 if (name == "assembleDebug") {
  finalizedBy(copyDebugApkToRoot)
 }
}
