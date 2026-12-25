plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Подпись — только из окружения: путь к ключу не должен жить в публичном репозитории.
// Конфигурация создаётся лишь когда ключ есть, иначе любая задача (даже тесты) падала бы на
// этапе настройки проекта — что и случилось в CI.
val keystorePath: String = System.getenv("BYECENSOR_KEYSTORE").orEmpty()
val keystorePass: String = System.getenv("BYECENSOR_KEYSTORE_PASS").orEmpty()
val haveKey: Boolean = keystorePath.isNotBlank() && keystorePass.isNotBlank()

// Ядро в репозитории не лежит (его скачивает scripts/fetch-core.sh), и сборка без него
// проходила молча: APK получался вдвое легче, а приложение падало с «нет ядра libxray.so».
// Пусть лучше падает сборка — с внятным текстом.
val kernel = file("src/main/jniLibs/arm64-v8a/libxray.so")
require(kernel.exists()) {
    "нет ядра: запустите scripts/fetch-core.sh (ожидается ${kernel.absolutePath})"
}

// Без этой мелочи tun-режим не работает вовсе: Java помечает дескрипторы close-on-exec, и ядро
// получает номер, за которым ничего нет. Собирается scripts/build-fdpass.sh (нужен NDK).
val fdpass = file("src/main/jniLibs/arm64-v8a/libfdpass.so")
require(fdpass.exists()) {
    "нет libfdpass.so: запустите scripts/build-fdpass.sh (ожидается ${fdpass.absolutePath})"
}

android {
    namespace = "ru.uvw.byecensor"
    compileSdk = 34

    defaultConfig {
        applicationId = "ru.uvw.byecensor"
        minSdk = 33
        targetSdk = 34
        versionCode = 211
        versionName = "0.36.19"
        // только arm64: ядро Xray собрано под него, и держать в APK чужие архитектуры незачем
        ndk { abiFilters += listOf("arm64-v8a") }
    }

    signingConfigs {
        if (haveKey) {
            create("release") {
                storeFile = file(keystorePath)
                storePassword = keystorePass
                keyAlias = System.getenv("BYECENSOR_KEY_ALIAS") ?: "byecensor"
                keyPassword = keystorePass
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            if (haveKey) signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    // ядро лежит в jniLibs под именем libxray.so: Android 10+ не даёт запускать файлы из
    // каталога данных приложения, а из nativeLibraryDir — даёт
    packaging {
        jniLibs { useLegacyPackaging = true }
    }
}

// Без ключа assembleRelease даёт неподписанный APK — это то, что нужно F-Droid: он собирает
// и подписывает сам. Свой релиз подписывается, когда BYECENSOR_KEYSTORE задан; без ключа
// просто говорим об этом в журнал сборки, а не падаем.
tasks.matching { it.name == "assembleRelease" }.configureEach {
    doFirst {
        if (!haveKey) {
            logger.warn(
                "BYECENSOR_KEYSTORE/BYECENSOR_KEYSTORE_PASS не заданы — " +
                    "APK будет неподписанным (режим F-Droid)",
            )
        }
    }
}

dependencies {
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("org.json:json:20240303")
    testImplementation("junit:junit:4.13.2")
}
