dependencies {
    implementation(project(":support:database-support"))
    implementation(project(":support:workflow-support"))
    implementation(project(":components:listings-data"))

    testImplementation(project(":components:profile"))
    testImplementation(testFixtures(project(":support:database-support")))
}
