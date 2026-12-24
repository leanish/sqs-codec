plugins {
    `java-library`
    id("io.github.leanish.java-conventions")
}

group = "io.github.leanish"
version = "0.6.3-SNAPSHOT"
description = "AWS SQS payload interceptor for automatic compression and encoding."

// Mockito loads as a JVM agent instead of attaching itself at runtime, which JDK 21+ warns about and sandboxes forbid.
val mockitoAgent = configurations.create("mockitoAgent")

val targetJavaVersion = 17
val defaultTestRuntimeJavaVersion = 25

dependencies {
    compileOnly(platform("software.amazon.awssdk:bom:2.60.4"))
    testImplementation(platform("software.amazon.awssdk:bom:2.60.4"))
    testImplementation(platform("org.mockito:mockito-bom:5.25.0"))
    mockitoAgent(platform("org.mockito:mockito-bom:5.25.0"))
    testImplementation(platform("org.testcontainers:testcontainers-bom:2.0.5"))

    // Consumers provide AWS SDK versions; keep it compileOnly to avoid forcing a version.
    compileOnly("software.amazon.awssdk:sqs")

    implementation("com.github.luben:zstd-jni:1.6.0-2")
    implementation("org.xerial.snappy:snappy-java:1.1.10.12")

    testImplementation("software.amazon.awssdk:sqs")

    testImplementation("org.mockito:mockito-core")
    mockitoAgent("org.mockito:mockito-core") { isTransitive = false }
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
    // A local variable, so the lambda below captures the file collection rather than the build script, which the
    // configuration cache can't store.
    val agent: FileCollection = mockitoAgent
    inputs.files(agent).withPropertyName("mockitoAgent").withNormalizer(ClasspathNormalizer::class.java)
    jvmArgumentProviders.add(CommandLineArgumentProvider { listOf("-javaagent:${agent.singleFile.absolutePath}") })
}

tasks.test {
    // DocumentedVersionTest compares the version in the docs with the changelog.
    inputs.files("CHANGELOG.md", "README.md", "docs/reference.md")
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

// The conventions configure PIT; integration tests need Docker, zstd-jni needs native access in PIT's test JVMs, and
// Mockito loads there as an agent too.
pitest {
    excludedGroups = listOf("integration")
    jvmArgs = mockitoAgent.elements.map { agent ->
        listOf("--enable-native-access=ALL-UNNAMED", "-javaagent:${agent.single().asFile.absolutePath}")
    }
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
