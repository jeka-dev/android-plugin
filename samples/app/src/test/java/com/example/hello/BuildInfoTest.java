package com.example.hello;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/** A local unit test, run on the JVM by 'jeka project: test'. */
class BuildInfoTest {

    @Test
    void buildConfig_comesFromTheProperties() {
        assertEquals("jeka.properties", BuildConfig.GREETING_SOURCE);
    }

    @Test
    void resourceIds_areGenerated() {
        assertNotEquals(0, R.string.greeting);
    }
}
