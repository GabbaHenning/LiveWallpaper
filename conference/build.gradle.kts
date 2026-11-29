plugins {
    kotlin("jvm")
}

dependencies {
    implementation(project(":dsp"))
    // Selbst-signierte Zertifikate ohne interne JDK-APIs (funktioniert so auch auf Android).
    implementation("org.bouncycastle:bcpkix-jdk18on:1.78.1")
    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnit()
}
