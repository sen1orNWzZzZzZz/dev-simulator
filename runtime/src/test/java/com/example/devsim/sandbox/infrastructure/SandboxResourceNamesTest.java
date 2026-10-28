package com.example.devsim.sandbox.infrastructure;

import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class SandboxResourceNamesTest {
    @Test void equalShortPrefixesNeverReuseAnotherCaseWorkspace() {
        assertThat(DockerDesktopSandboxProvider.resourceSuffix("11111111-1111-0000-0000-000000000001"))
                .isNotEqualTo(DockerDesktopSandboxProvider.resourceSuffix("11111111-1111-0000-0000-000000000002"));
    }
}
