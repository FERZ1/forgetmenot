import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}

// Номер сборки растёт с каждым коммитом: CI передаёт число коммитов через
// переменную окружения. Android ставит обновление поверх, только если номер больше.
val buildNumber: Int = System.getenv("FMN_VERSION_CODE")?.toIntOrNull() ?: 1

// Ключ подписи приходит только из окружения CI (секреты GitHub) и в репозитории не лежит.
val releaseKeystore: String? = System.getenv("FMN_KEYSTORE_PATH")?.takeIf { it.isNotBlank() }

android {
    namespace = "com.programulsky.forgetmenot"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.programulsky.forgetmenot"
        minSdk = 26
        targetSdk = 35
        versionCode = buildNumber
        versionName = "0.10.0"
    }

    signingConfigs {
        if (releaseKeystore != null) {
            create("release") {
                storeFile = file(releaseKeystore)
                storePassword = System.getenv("FMN_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("FMN_KEY_ALIAS")
                keyPassword = System.getenv("FMN_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            // Без сжатия кода: приложение небольшое, а ошибки сжатия видны только на телефоне.
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
        }
        debug {
            // Отладочная сборка ставится рядом с основной и не трогает её данные.
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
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

    lint {
        abortOnError = true
        warningsAsErrors = false
        lintConfig = file("lint.xml")
    }

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
}

ksp {
    // Схема базы сохраняется в репозитории: по ней пишутся миграции на следующих этапах.
    arg("room.schemaLocation", "$projectDir/schemas")
}

tasks.withType<KotlinCompile>().configureEach {
    compilerOptions.jvmTarget.set(JvmTarget.JVM_17)
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.navigation:navigation-compose:2.8.5")

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")

    // Фоновая синхронизация раз в 15 минут и повтор, когда появится сеть.
    implementation("androidx.work:work-runtime-ktx:2.9.1")

    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    ksp("androidx.room:room-compiler:2.6.1")

    testImplementation("junit:junit:4.13.2")
    // В обычных проверках на компьютере org.json из Android — пустышка; нужна настоящая.
    testImplementation("org.json:json:20240303")
}
