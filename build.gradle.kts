plugins {
    `java-library`
    id("io.github.leanish.java-conventions")
}

group = "io.github.leanish"
version = "0.7.0-SNAPSHOT"
description = "AWS SQS payload interceptor for automatic compression and encoding."

val targetJavaVersion = 17
val defaultTestRuntimeJavaVersion = 25

dependencies {
    compileOnly(platform("software.amazon.awssdk:bom:2.61.6"))
    testImplementation(platform("software.amazon.awssdk:bom:2.61.6"))
    testImplementation(platform("org.testcontainers:testcontainers-bom:2.0.5"))

    // Consumers provide AWS SDK versions; keep it compileOnly to avoid forcing a version.
    compileOnly("software.amazon.awssdk:sqs")

    implementation("com.github.luben:zstd-jni:1.6.0-3")
    implementation("org.xerial.snappy:snappy-java:1.1.10.13")

    testImplementation("software.amazon.awssdk:sqs")

    testImplementation("org.testcontainers:testcontainers-junit-jupiter")
    testImplementation("org.testcontainers:testcontainers-localstack")
}

java {
    // Keep IDE/tooling metadata aligned with the compile release target.
    sourceCompatibility = JavaVersion.toVersion(targetJavaVersion)
}

tasks.withType<JavaCompile>().configureEach {
    options.release.set(targetJavaVersion)
}

val testRuntimeJavaVersion = providers.gradleProperty("sqsCodec.testRuntimeJdkVersion")
    .map(String::toInt)
    .orElse(defaultTestRuntimeJavaVersion)
val testRuntimeLauncher = project.extensions.getByType<JavaToolchainService>().launcherFor {
    languageVersion.set(testRuntimeJavaVersion.map(JavaLanguageVersion::of))
}

tasks.withType<Test>().configureEach {
    // The JDK the workflow matrix asks for, whichever one runs Gradle.
    javaLauncher.set(testRuntimeLauncher)
    // Enables native access for zstd-jni on runtimes that restrict it (warnings now, failures in a future JDK).
    jvmArgs("--enable-native-access=ALL-UNNAMED")
}

tasks.test {
    // DocumentedVersionTest compares the versions in these files.
    inputs.files("CHANGELOG.md", "README.md", "build.gradle.kts", "docs/reference.md")
        .withPropertyName("documentedVersion")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}

tasks.jacocoTestCoverageVerification {
    violationRules {
        rules.forEach { rule ->
            rule.limits.forEach { limit ->
                limit.minimum = "0.90".toBigDecimal()
            }
        }
    }
}

// The conventions configure PIT; integration tests need Docker, and zstd-jni needs native access in PIT's test JVMs.
pitest {
    excludedGroups = listOf("integration")
    jvmArgs = listOf("--enable-native-access=ALL-UNNAMED")
}

// PIT's task is a JavaExec rather than a Test, so it needs the test runtime set separately.
tasks.named<JavaExec>("pitest") {
    javaLauncher.set(testRuntimeLauncher)
}

publishing {
    publications.named<MavenPublication>("mavenJava") {
        pom {
            licenses {
                license {
                    name = "The MIT License"
                    url = "https://opensource.org/licenses/MIT"
                }
            }
        }
    }
    // The publishing workflow's prepare job stages the publications here; its publish job uploads exactly these files.
    repositories {
        maven {
            name = "Staging"
            url = uri(layout.buildDirectory.dir("publication-staging"))
        }
    }
}
