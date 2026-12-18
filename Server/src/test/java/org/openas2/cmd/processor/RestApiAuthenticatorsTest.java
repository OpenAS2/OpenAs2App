package org.openas2.cmd.processor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.openas2.OpenAS2Exception;
import org.openas2.cmd.processor.restapi.ApiAuthenticator;
import org.openas2.cmd.processor.restapi.BasicAuthenticator;
import org.openas2.cmd.processor.restapi.OidcAuthenticator;

/**
 * Verifies which ways of authenticating the REST API accepts for its settings: the administrator's Basic login on
 * its own by default so existing installations are unchanged, OIDC bearer tokens alongside it when turned on, and
 * the Basic login turned off when asked.
 */
public class RestApiAuthenticatorsTest {

    @Test
    public void onlyTheAdministratorLoginIsAcceptedByDefault() throws Exception {
        List<ApiAuthenticator> authenticators = RestCommandProcessor.buildAuthenticators(new HashMap<String, String>(), "admin", "pw");
        assertEquals(1, authenticators.size());
        assertTrue(authenticators.get(0) instanceof BasicAuthenticator);
    }

    @Test
    public void bearerTokensAreAcceptedAlongsideTheAdministratorLoginWhenOidcIsOn() throws Exception {
        List<ApiAuthenticator> authenticators = RestCommandProcessor.buildAuthenticators(oidc(), "admin", "pw");
        assertEquals(2, authenticators.size());
        assertTrue(authenticators.get(0) instanceof BasicAuthenticator, "the administrator login stays as the fallback");
        assertTrue(authenticators.get(1) instanceof OidcAuthenticator);
    }

    @Test
    public void theAdministratorLoginCanBeTurnedOff() throws Exception {
        Map<String, String> settings = oidc();
        settings.put(RestCommandProcessor.PARAM_BASIC_AUTH_ENABLED, "false");
        List<ApiAuthenticator> authenticators = RestCommandProcessor.buildAuthenticators(settings, "admin", "pw");
        assertEquals(1, authenticators.size());
        assertTrue(authenticators.get(0) instanceof OidcAuthenticator);
    }

    @Test
    public void oidcTurnedOnWithoutAnIssuerStopsTheServerStarting() {
        Map<String, String> settings = oidc();
        settings.remove(OidcAuthenticator.PARAM_ISSUER);
        assertThrows(OpenAS2Exception.class, () -> RestCommandProcessor.buildAuthenticators(settings, "admin", "pw"));
    }

    private static Map<String, String> oidc() {
        Map<String, String> settings = new HashMap<String, String>();
        settings.put(OidcAuthenticator.PARAM_ENABLED, "true");
        // Nothing listens here: the configuration fails to load, which only means bearer tokens are refused
        settings.put(OidcAuthenticator.PARAM_ISSUER, "http://127.0.0.1:9/tenant/v2.0");
        settings.put(OidcAuthenticator.PARAM_AUDIENCE, "api://openas2");
        return settings;
    }
}
