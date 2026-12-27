/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.sqs.codec;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.lang.module.ModuleDescriptor.Version;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class DocumentedVersionTest {

    private static final Pattern INSTALL_SNIPPET = Pattern.compile("io\\.github\\.leanish:sqs-codec:([^\"'`\\s]*)");
    private static final Pattern BUILD_VERSION = Pattern.compile("(?m)^version = \"(\\d+\\.\\d+\\.\\d+)(-SNAPSHOT)?\"$");
    private static final Pattern RELEASE_HEADING = Pattern.compile("## (\\d+\\.\\d+\\.\\d+) - \\d{4}-\\d{2}-\\d{2}");

    @ParameterizedTest
    @ValueSource(strings = {"README.md", "docs/reference.md"})
    void installSnippetsNameTheNewestRelease(String path) throws IOException {
        List<String> versions = INSTALL_SNIPPET.matcher(Files.readString(Path.of(path))).results()
                .map(match -> match.group(1))
                .toList();

        assertThat(versions).isNotEmpty().containsOnly(newestReleasedVersion());
    }

    @Test
    void buildVersionIsTheNewestReleaseOrASnapshotOfALaterOne() throws IOException {
        Matcher build = BUILD_VERSION.matcher(Files.readString(Path.of("build.gradle.kts")));
        assertThat(build.find()).isTrue();

        int order = Version.parse(build.group(1)).compareTo(Version.parse(newestReleasedVersion()));
        assertThat(Integer.signum(order)).as("build version: %s", build.group()).isEqualTo(build.group(2) == null ? 0 : 1);
    }

    private static String newestReleasedVersion() throws IOException {
        String heading = Files.readAllLines(Path.of("CHANGELOG.md")).stream()
                .filter(line -> line.startsWith("## ") && !line.equals("## Unreleased"))
                .findFirst()
                .orElseThrow();
        Matcher release = RELEASE_HEADING.matcher(heading);
        assertThat(release.matches()).as("release heading: %s", heading).isTrue();
        return release.group(1);
    }
}
