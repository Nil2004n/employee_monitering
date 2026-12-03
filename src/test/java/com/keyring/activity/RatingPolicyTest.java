package com.keyring.activity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import org.junit.jupiter.api.Test;

class RatingPolicyTest {
    @Test
    void unlistedAppsAndDomainsAreUncategorizedAndRolesOverrideDefaults() throws Exception {
        RatingPolicy p = RatingPolicy.parse("{\"policyVersion\":\"v1\",\"workspace\":\"TEST-WS\",\"defaults\":{\"apps\":{\"code\":\"productive\"},"
                + "\"domains\":{\"example.com\":\"neutral\"}},\"roles\":{\"qa\":{\"apps\":{\"code\":\"neutral\"}}}}");
        assertEquals(RatingPolicy.Category.PRODUCTIVE, p.app("code", "employee"));
        assertEquals(RatingPolicy.Category.NEUTRAL, p.app("code", "qa"));
        assertNull(p.app("unknown", "employee"));
        assertNull(p.domain("other.com", "employee"));
        assertEquals(RatingPolicy.Category.NEUTRAL, p.domain("example.com", "qa"));
        assertTrue(p.appliesTo("TEST-WS"));
        assertFalse(p.appliesTo("OTHER-WS"));
        assertEquals("unspecified", p.source());
    }

    @Test
    void invalidPoliciesAreRejectedNotGuessed() {
        for (String bad : new String[] {"not json", "{}", "{\"policyVersion\":\"\"}",
                "{\"policyVersion\":\"v\",\"defaults\":{\"apps\":{\"code\":\"great\"}}}",
                "{\"policyVersion\":\"v\",\"defaults\":{\"apps\":{\"Bad Name!\":\"neutral\"}}}",
                "{\"policyVersion\":\"v\",\"defaults\":{\"domains\":{\"https://x.com/p\":\"neutral\"}}}"}) {
            assertThrows(IOException.class, () -> RatingPolicy.parse(bad), bad);
        }
    }
}
