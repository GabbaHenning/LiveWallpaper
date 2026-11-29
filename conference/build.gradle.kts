plugins {
    kotlin("jvm")
}

dependencies {
    implementation(project(":dsp"))
    // Selbst-signierte Zertifikate ohne interne JDK-APIs (funktioniert so auch auf Android).
    implementation("org.bouncycastle:bcpkix-jdk18on:1.85")
    implementation("org.bouncycastle:bcprov-jdk18on:1.85") // explizit, passend zu bcpkix (Sicherheitsfixes)
    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnit()
}
