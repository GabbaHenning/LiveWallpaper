plugins {
    kotlin("jvm")
}

dependencies {
    implementation(project(":dsp"))
    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnit()
}
