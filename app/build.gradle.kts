import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// ---------- اطلاعات امضا (keystore) ----------
// اکشن گیت‌هاب keystore رمزنگاری‌شده را در یک پوشه موقت باز می‌کند و مسیر فایل
// signing.properties را با -PucSigningProps می‌دهد. کلید هرگز به‌صورت متن ساده در مخزن نیست.
// اگر این پارامتر نبود (مثلاً بیلد محلی)، با کلید دیباگ امضا می‌شود.
val signingFile: File? = (project.findProperty("ucSigningProps") as String?)
    ?.takeIf { it.isNotBlank() }
    ?.let { File(it) }
    ?.takeIf { it.exists() }

val signingProps = Properties().apply {
    signingFile?.inputStream()?.use { load(it) }
}

// ---------- نسخه برنامه (از طریق اکشن تنظیم می‌شود) ----------
val ucVersionCode = (project.findProperty("ucVersionCode") as String?)?.toIntOrNull() ?: 1
val ucVersionName = (project.findProperty("ucVersionName") as String?) ?: "1.0.0"

android {
    namespace = "com.ucmixnet.app"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.ucmixnet.app"
        minSdk = 24
        targetSdk = 34
        versionCode = ucVersionCode
        versionName = ucVersionName
    }

    signingConfigs {
        create("release") {
            val sf = signingFile
            if (sf != null) {
                val ks = File(signingProps.getProperty("storeFile"))
                // مسیر نسبی نسبت به پوشه signing.properties حساب می‌شود
                storeFile = if (ks.isAbsolute) ks else File(sf.parentFile, ks.path)
                storePassword = signingProps.getProperty("storePassword")
                keyAlias = signingProps.getProperty("keyAlias")
                keyPassword = signingProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = if (signingFile != null) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}
