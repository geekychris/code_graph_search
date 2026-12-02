package com.codegraph.tests;

import com.fasterxml.jackson.core.Version;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * CGS-22: jackson-databind 2.17.1 carries 12 advisories (worst high, GHSA-rmj7-2vxq-3g9f
 * et al.), fixed by 2.18.11. Asserts the resolved runtime artifact, not the pom.xml text,
 * so it only passes once the dependency actually upgrades.
 */
class VulnerableDependencyVersionTest {

    @Test
    void jacksonDatabindIsPastKnownAdvisories() {
        Version v = new ObjectMapper().version();
        boolean fixed = v.getMajorVersion() > 2
                || (v.getMajorVersion() == 2 && v.getMinorVersion() > 18)
                || (v.getMajorVersion() == 2 && v.getMinorVersion() == 18 && v.getPatchLevel() >= 11);
        assertThat(fixed)
                .as("jackson-databind %s.%s.%s must be >= 2.18.11 to fix GHSA-rmj7-2vxq-3g9f and related advisories",
                        v.getMajorVersion(), v.getMinorVersion(), v.getPatchLevel())
                .isTrue();
    }
}
