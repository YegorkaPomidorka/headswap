plugins {
    // версия — KGP из buildscript корневого build.gradle.kts
    id("org.jetbrains.kotlin.jvm")
}

// Как у :app: байткод 17 без привязки к установленному JDK (тулчейн не качаем)
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    // AirPlay: X25519/Ed25519/ChaCha20-Poly1305/HKDF-SHA512; та же версия, что тянет Kadb в :app
    implementation("org.bouncycastle:bcprov-jdk18on:1.86")

    testImplementation("junit:junit:4.13.2")
}
