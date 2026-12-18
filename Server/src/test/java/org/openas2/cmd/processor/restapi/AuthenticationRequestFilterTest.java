package org.openas2.cmd.processor.restapi;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.core.MultivaluedHashMap;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;
import jakarta.ws.rs.core.UriInfo;

/**
 * Verifies how the REST API reads and checks HTTP Basic credentials.
 * <p>
 * The filter split the decoded credentials on every colon, so a password containing one could never log in,
 * and an empty password or a header that was not valid Base64 escaped as an exception and a 500 instead of a
 * 401. It also decoded whatever followed the word "Basic" anywhere in the header without checking the scheme,
 * compared the credentials with {@code equals}, which returns sooner the less of the value matches, and
 * installed a security context reporting every caller as an administrator before it had checked anything.
 */
public class AuthenticationRequestFilterTest {

    private static final String USER = "admin";
    private static final String PASSWORD = "s3cret";

    private final AuthenticationRequestFilter filter = new AuthenticationRequestFilter();

    @BeforeEach
    public void setUp() {
        AuthenticationRequestFilter.setCredentials(USER, PASSWORD);
    }

    @AfterEach
    public void tearDown() {
        AuthenticationRequestFilter.setCredentials(null, null);
    }

    @Test
    public void theConfiguredCredentialsAreAccepted() throws Exception {
        ContainerRequestContext request = request(basic(USER + ":" + PASSWORD));
        filter.filter(request);
        assertAccepted(request, USER);
    }

    @Test
    public void aPasswordContainingAColonIsAccepted() throws Exception {
        AuthenticationRequestFilter.setCredentials(USER, "pa:ss:word");
        ContainerRequestContext request = request(basic(USER + ":pa:ss:word"));
        filter.filter(request);
        assertAccepted(request, USER);
    }

    @Test
    public void theSchemeIsMatchedWithoutRegardToCase() throws Exception {
        ContainerRequestContext request = request("basic " + encode(USER + ":" + PASSWORD));
        filter.filter(request);
        assertAccepted(request, USER);
    }

    @Test
    public void aWrongPasswordIsRefused() throws Exception {
        ContainerRequestContext request = request(basic(USER + ":wrong"));
        filter.filter(request);
        assertRefused(request);
    }

    @Test
    public void aWrongUserIsRefused() throws Exception {
        ContainerRequestContext request = request(basic("someoneelse:" + PASSWORD));
        filter.filter(request);
        assertRefused(request);
    }

    @Test
    public void aPasswordThatOnlyStartsWithTheConfiguredOneIsRefused() throws Exception {
        ContainerRequestContext request = request(basic(USER + ":" + PASSWORD + "extra"));
        filter.filter(request);
        assertRefused(request);
    }

    @Test
    public void aMissingHeaderIsRefused() throws Exception {
        ContainerRequestContext request = request(null);
        filter.filter(request);
        assertRefused(request);
    }

    @Test
    public void anEmptyPasswordIsRefusedRatherThanFailingTheRequest() throws Exception {
        ContainerRequestContext request = request(basic(USER + ":"));
        filter.filter(request);
        assertRefused(request);
    }

    @Test
    public void anEmptyPasswordIsRefusedEvenWhenNoPasswordIsConfigured() throws Exception {
        // A blank password setting must not turn into a login that needs only the user ID
        AuthenticationRequestFilter.setCredentials(USER, "");
        ContainerRequestContext request = request(basic(USER + ":"));
        filter.filter(request);
        assertRefused(request);
    }

    @Test
    public void credentialsWithoutAColonAreRefusedRatherThanFailingTheRequest() throws Exception {
        ContainerRequestContext request = request(basic(USER));
        filter.filter(request);
        assertRefused(request);
    }

    @Test
    public void credentialsThatAreNotBase64AreRefusedRatherThanFailingTheRequest() throws Exception {
        ContainerRequestContext request = request("Basic !!!not-base64!!!");
        filter.filter(request);
        assertRefused(request);
    }

    @Test
    public void anotherSchemeIsRefusedEvenIfItCarriesTheRightCredentials() throws Exception {
        ContainerRequestContext request = request("Bearer " + encode(USER + ":" + PASSWORD));
        filter.filter(request);
        assertRefused(request);
    }

    @Test
    public void theSchemeOnItsOwnIsRefused() throws Exception {
        ContainerRequestContext request = request("Basic");
        filter.filter(request);
        assertRefused(request);
    }

    @Test
    public void nothingIsAcceptedWhenNoCredentialsAreConfigured() throws Exception {
        AuthenticationRequestFilter.setCredentials(null, null);
        ContainerRequestContext request = request(basic(USER + ":" + PASSWORD));
        filter.filter(request);
        assertRefused(request);
    }

    @Test
    public void nothingIsAcceptedWhenNoAuthenticatorIsConfigured() throws Exception {
        AuthenticationRequestFilter.setAuthenticators(java.util.Collections.<ApiAuthenticator>emptyList());
        ContainerRequestContext request = request(basic(USER + ":" + PASSWORD));
        filter.filter(request);
        ArgumentCaptor<Response> response = ArgumentCaptor.forClass(Response.class);
        verify(request).abortWith(response.capture());
        assertEquals(401, response.getValue().getStatus());
        verify(request, never()).setSecurityContext(any(SecurityContext.class));
    }

    /* ------------------------------------------------------------------------------------- fixtures */

    private static String encode(String credentials) {
        return Base64.getEncoder().encodeToString(credentials.getBytes(StandardCharsets.UTF_8));
    }

    private static String basic(String credentials) {
        return "Basic " + encode(credentials);
    }

    private static ContainerRequestContext request(String authorization) {
        ContainerRequestContext request = mock(ContainerRequestContext.class);
        when(request.getHeaderString("Authorization")).thenReturn(authorization);
        MultivaluedMap<String, String> headers = new MultivaluedHashMap<String, String>();
        if (authorization != null) {
            headers.putSingle("Authorization", authorization);
        }
        lenient().when(request.getHeaders()).thenReturn(headers);
        UriInfo uriInfo = mock(UriInfo.class);
        when(uriInfo.getRequestUri()).thenReturn(URI.create("https://localhost:8443/api/partner/list"));
        when(request.getUriInfo()).thenReturn(uriInfo);
        return request;
    }

    private static void assertAccepted(ContainerRequestContext request, String expectedUser) {
        verify(request, never()).abortWith(any(Response.class));
        ArgumentCaptor<SecurityContext> context = ArgumentCaptor.forClass(SecurityContext.class);
        verify(request).setSecurityContext(context.capture());
        assertNotNull(context.getValue().getUserPrincipal(), "an accepted request must carry who made it");
        assertEquals(expectedUser, context.getValue().getUserPrincipal().getName(),
                "the principal must be the user who authenticated, not a fixed name");
        assertTrue(context.getValue().getUserPrincipal() instanceof ApiPrincipal, "the audit log reads the caller from an ApiPrincipal");
        assertEquals(ApiPrincipal.AUTH_BASIC, ((ApiPrincipal) context.getValue().getUserPrincipal()).getAuthMethod());
        assertTrue(context.getValue().isUserInRole(AuthenticationRequestFilter.ADMIN_ROLE),
                "the configured user is the administrator");
        assertTrue(context.getValue().isUserInRole(ApiSecurityContext.API_USER_ROLE),
                "every authenticated caller is in the role the resource methods require");
        assertTrue(((ApiPrincipal) context.getValue().getUserPrincipal()).hasPermission(ApiPermissions.PARTNERSHIP_WRITE),
                "the administrator holds every permission");
        assertTrue(context.getValue().isSecure(), "a request received over https must be reported as secure");
        assertEquals(SecurityContext.BASIC_AUTH, context.getValue().getAuthenticationScheme());
    }

    private static void assertRefused(ContainerRequestContext request) {
        ArgumentCaptor<Response> response = ArgumentCaptor.forClass(Response.class);
        verify(request).abortWith(response.capture());
        assertEquals(401, response.getValue().getStatus(), "bad or missing credentials must get a 401, not a server error");
        assertNotNull(response.getValue().getHeaderString("WWW-Authenticate"), "a 401 must say which scheme to use");
        verify(request, never()).setSecurityContext(any(SecurityContext.class));
    }

    @Test
    public void parsingKeepsEverythingAfterTheFirstColonAsThePassword() {
        String[] parsed = BasicAuthenticator.parseCredentials(encode("user:a:b:"));
        assertNotNull(parsed);
        assertEquals("user", parsed[0]);
        assertEquals("a:b:", parsed[1]);
        assertNull(BasicAuthenticator.parseCredentials(encode(":password")), "a user ID is required");
    }
}
