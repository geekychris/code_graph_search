package com.codegraph.tests;

import java.util.UUID;

/** Builds throwaway test credentials at run time so no credential-like literal lives in source. */
final class TestSecrets {
    private TestSecrets() {}

    /** A unique, random value; the label only helps when reading a failing assertion. */
    static String newToken(String label) {
        return label + "-" + UUID.randomUUID();
    }
}
