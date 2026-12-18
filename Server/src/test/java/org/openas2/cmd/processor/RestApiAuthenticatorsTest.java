package org.openas2.cmd.processor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openas2.OpenAS2Exception;
import org.openas2.cmd.processor.restapi.ApiAuthenticator;
import org.openas2.cmd.processor.restapi.BasicAuthenticator;
import org.openas2.cmd.processor.restapi.OidcAuthenticator;
import org.openas2.util.Properties;

/**
 * Verifies which ways of authenticating the REST API accepts for its settings: the administrator's Basic login on
 * its own by default so existing installations are unchanged, OIDC bearer tokens alongside it when turned on, and
 * the Basic login turned off when asked.
 */
public class RestApiAuthenticatorsTest {

    private final Map<String, String> savedProperties = new HashMap<String, String>();

    /*
     * The settings fall back to the OpenAS2 properties, which are held for the whole JVM and keep whatever earlier
     * tests loaded (another test's OIDC settings, for one), so each test here starts without any REST API property.
     */
    @BeforeEach
    public void clearRestApiProperties() {
        savedProperties.putAll(Properties.getProperties());
        Properties.getProperties().keySet().removeIf(key -> key.startsWith(RestCommandProcessor.PROPERTY_PREFIX));
    }

    @AfterEach
    public void restoreProperties() {
        Properties.getProperties().clear();
        Properties.getProperties().putAll(savedProperties);
    }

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

    @Test
    public void aSwitchThatIsNeitherTrueNorFalseStopsTheServerStarting() throws Exception {
        // Read as false, "yes" would lock the administrator out or silently leave OIDC off
        Map<String, String> settings = new HashMap<String, String>();
        settings.put(RestCommandProcessor.PARAM_BASIC_AUTH_ENABLED, "yes");
        assertThrows(OpenAS2Exception.class, () -> RestCommandProcessor.buildAuthenticators(settings, "admin", "pw"));
        settings.put(RestCommandProcessor.PARAM_BASIC_AUTH_ENABLED, "FALSE");
        assertTrue(RestCommandProcessor.buildAuthenticators(settings, "admin", "pw").isEmpty(), "true and false ignore case");
        settings.put(RestCommandProcessor.PARAM_BASIC_AUTH_ENABLED, " ");
        assertEquals(1, RestCommandProcessor.buildAuthenticators(settings, "admin", "pw").size(), "a blank setting takes the default");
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
