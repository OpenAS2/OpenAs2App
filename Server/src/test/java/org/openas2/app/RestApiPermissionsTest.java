package org.openas2.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;

import org.apache.commons.lang3.exception.ExceptionUtils;
import org.apache.http.Header;
import org.apache.http.NameValuePair;
import org.apache.http.client.entity.UrlEncodedFormEntity;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpDelete;
import org.apache.http.client.methods.HttpEntityEnclosingRequestBase;
import org.apache.http.client.methods.HttpGet;
import org.apache.http.client.methods.HttpPatch;
import org.apache.http.client.methods.HttpPost;
import org.apache.http.client.methods.HttpPut;
import org.apache.http.client.methods.HttpRequestBase;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.impl.client.HttpClients;
import org.apache.http.message.BasicNameValuePair;
import org.apache.http.util.EntityUtils;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestInstance.Lifecycle;
import org.openas2.cmd.processor.restapi.ApiAuthenticator;
import org.openas2.cmd.processor.restapi.ApiPermissions;
import org.openas2.cmd.processor.restapi.ApiPrincipal;
import org.openas2.cmd.processor.restapi.AuditFilter;
import org.openas2.cmd.processor.restapi.AuthenticationRequestFilter;
import org.openas2.util.Properties;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import jakarta.ws.rs.container.ContainerRequestContext;

/**
 * Verifies that a REST API caller can only run the commands their permissions allow.
 * <p>
 * Every caller used to be the administrator. Callers authenticated by a method that carries roles now get only
 * the permissions those roles grant, so a caller who may read partnerships must not be able to change or delete
 * them by any of the routes the API offers (POST, PUT, PATCH, DELETE), and a command with no permission of its
 * own must be refused to them. The administrator's Basic login must still be able to do everything.
 * <p>
 * The callers here are authenticated by a test authenticator that takes the user and roles from the header, so
 * the permission checks are tested apart from any particular way of proving who the caller is.
 */
@TestInstance(Lifecycle.PER_CLASS)
public class RestApiPermissionsTest extends BaseServerSetup {

    private static final String REST_HOST = "http://127.0.0.1:8089";
    private static final String BASE_URL = REST_HOST + "/api/";
    private static final String AUTH_USER = "admin";
    private static final String AUTH_PWD = "admin";

    private static OpenAS2Server serverInstance;

    @BeforeAll
    public void setUp() throws Exception {
        super.createFileSystemResources(this.getClass().getName());
        try (FileOutputStream fos = new FileOutputStream(openAS2PropertiesFile)) {
            fos.write("restapi.command.processor.enabled=true\n".getBytes());
            fos.write(("restapi.command.processor.baseuri=" + REST_HOST + "\n").getBytes());
            fos.write(("restapi.command.processor.userid=" + AUTH_USER + "\n").getBytes());
            fos.write(("restapi.command.processor.password=" + AUTH_PWD + "\n").getBytes());
            fos.write((ApiPermissions.ROLE_PROPERTY_PREFIX + "Reader=partner:read,partnership:read,cert:read,messages:read\n").getBytes());
            fos.write((ApiPermissions.ROLE_PROPERTY_PREFIX + "PartnershipEditor=partnership:read,partnership:write\n").getBytes());
        }
        System.setProperty(Properties.OPENAS2_PROPERTIES_FILE_PROP, openAS2PropertiesFile.getAbsolutePath());
        try {
            serverInstance = new OpenAS2Server.Builder().run(configDir.getAbsolutePath() + "/config.xml");
        } catch (Throwable e) {
            System.err.println("ERROR occurred: " + ExceptionUtils.getStackTrace(e));
            throw new Exception(e);
        }
        List<ApiAuthenticator> authenticators = new ArrayList<ApiAuthenticator>(AuthenticationRequestFilter.getAuthenticators());
        authenticators.add(new RolesInHeaderAuthenticator());
        AuthenticationRequestFilter.setAuthenticators(authenticators);
    }

    @AfterAll
    public void tearDown() throws Exception {
        if (serverInstance != null) {
            serverInstance.shutdown();
        }
        System.clearProperty(Properties.OPENAS2_PROPERTIES_FILE_PROP);
        // These are held for the whole JVM: leave no test authenticator, roles or role properties for later tests
        AuthenticationRequestFilter.setAuthenticators(new ArrayList<ApiAuthenticator>());
        ApiPermissions.configureRoles(new HashMap<String, String>());
        Properties.getProperties().keySet().removeIf(key -> key.startsWith(ApiPermissions.ROLE_PROPERTY_PREFIX));
    }

    @Test
    public void aReaderCanReadWhatTheirRolesAllow() throws Exception {
        assertResult(200, "OK", call(new HttpGet(BASE_URL + "partnership/list"), as("reader", "Reader")));
        assertResult(200, "OK", call(new HttpGet(BASE_URL + "partner/view/PartnerA"), as("reader", "Reader")));
        assertResult(200, "OK", call(new HttpGet(BASE_URL + "cert/list"), as("reader", "Reader")));
    }

    @Test
    public void aReaderCannotChangeAnythingByAnyRoute() throws Exception {
        String reader = as("reader", "Reader");
        assertResult(403, "partnership:write", call(form(new HttpPost(BASE_URL + "partnership/delete/MyCompany-to-PartnerA")), reader));
        assertResult(403, "partnership:write", call(form(new HttpPatch(BASE_URL + "partnership/MyCompany-to-PartnerA"), "subject", "changed"), reader));
        assertResult(403, "partner:write", call(new HttpDelete(BASE_URL + "partner/PartnerB"), reader));
        assertResult(403, "partner:write", call(form(new HttpPut(BASE_URL + "partner/NewPartner"), "as2_id", "NEW_OID"), reader));
        assertResult(403, "cert:write", call(form(new HttpPost(BASE_URL + "cert/clear")), reader));
        assertResult(403, "log:write", call(form(new HttpPost(BASE_URL + "log/setlevel"), "0", "DEBUG"), reader));

        String partnerships = call(new HttpGet(BASE_URL + "partnership/list"), adminBasic())[1];
        assertTrue(partnerships.contains("MyCompany-to-PartnerA"), "a refused delete must leave the partnership alone");
        assertTrue(call(new HttpGet(BASE_URL + "partner/list"), adminBasic())[1].contains("PartnerB"),
                "a refused delete must leave the partner alone");
        assertTrue(call(new HttpGet(BASE_URL + "cert/list"), adminBasic())[1].contains("partnera"),
                "a refused clear must leave the certificates alone");
    }

    @Test
    public void aCallerCannotReadWhatTheirRolesDoNotCover() throws Exception {
        String editor = as("editor", "PartnershipEditor");
        assertResult(403, "partner:read", call(new HttpGet(BASE_URL + "partner/list"), editor));
        assertResult(403, "messages:read", call(new HttpGet(BASE_URL + "messages/mdn/some-message-id"), editor));
        assertResult(200, "OK", call(new HttpGet(BASE_URL + "partnership/list"), editor));
    }

    @Test
    public void aCallerWithTheWritePermissionCanChangeThatKindOfObject() throws Exception {
        String[] result = call(form(new HttpPatch(BASE_URL + "partnership/MyCompany-to-PartnerA"), "subject", "Patched by the editor"),
                as("editor", "PartnershipEditor"));
        assertResult(200, "OK", result);
        assertTrue(call(new HttpGet(BASE_URL + "partnership/view/MyCompany-to-PartnerA"), adminBasic())[1].contains("Patched by the editor"));
    }

    @Test
    public void aCommandWithoutAPermissionOfItsOwnIsOnlyForAnAdministrator() throws Exception {
        assertResult(403, "every permission", call(new HttpGet(BASE_URL + "nosuchresource/list"), as("reader", "Reader")));
        String[] admin = call(new HttpGet(BASE_URL + "nosuchresource/list"), adminBasic());
        assertNotEquals("403", admin[0], "the administrator must still reach an unmapped command: " + admin[1]);
    }

    @Test
    public void aCallerWithNoRolesCanOnlyAskForTheVersion() throws Exception {
        String nobody = as("nobody", "");
        assertResult(200, "OK", call(new HttpGet(BASE_URL), nobody));
        assertResult(403, "partnership:read", call(new HttpGet(BASE_URL + "partnership/list"), nobody));
    }

    @Test
    public void theAdministratorLoginCanStillDoEverything() throws Exception {
        assertResult(200, "OK", call(new HttpGet(BASE_URL + "partner/list"), adminBasic()));
        assertResult(200, "OK", call(form(new HttpPatch(BASE_URL + "partner/PartnerA"), "email", "admin@example.com"), adminBasic()));
    }

    @Test
    public void aRefusalNamesEveryAcceptedSchemeOrRecordsTheDenial() throws Exception {
        String[] unauthenticated = call(new HttpGet(BASE_URL + "partner/list"), null);
        assertEquals("401", unauthenticated[0]);
        assertTrue(unauthenticated[2].contains("Basic") && unauthenticated[2].contains("RolesInHeader"),
                "a 401 must offer every accepted scheme: " + unauthenticated[2]);

        ch.qos.logback.classic.Logger audit = (ch.qos.logback.classic.Logger) LoggerFactory.getLogger(AuditFilter.AUDIT_LOGGER);
        ListAppender<ILoggingEvent> captured = new ListAppender<ILoggingEvent>();
        captured.start();
        audit.addAppender(captured);
        try {
            call(new HttpDelete(BASE_URL + "partner/PartnerB"), as("reader", "Reader"));
        } finally {
            audit.detachAppender(captured);
        }
        assertEquals(1, captured.list.size());
        assertEquals("user=reader auth=test method=DELETE resource=partner action=delete id=PartnerB result=DENIED status=403",
                captured.list.get(0).getFormattedMessage());
    }

    /* ------------------------------------------------------------------------------------- fixtures */

    /** Authenticates "RolesInHeader user;Role1,Role2" as that user with those roles. */
    public static class RolesInHeaderAuthenticator implements ApiAuthenticator {
        @Override
        public String getScheme() {
            return "RolesInHeader";
        }

        @Override
        public String getChallenge() {
            return "RolesInHeader";
        }

        @Override
        public ApiPrincipal authenticate(String credentials, ContainerRequestContext request) {
            String[] parts = credentials.split(";", -1);
            List<String> roles = parts.length > 1 && parts[1].length() > 0 ? Arrays.asList(parts[1].split(",")) : new ArrayList<String>();
            return new ApiPrincipal(parts[0], "test", ApiPermissions.forRoles(roles));
        }
    }

    private static String as(String user, String roles) {
        return "RolesInHeader " + user + ";" + roles;
    }

    private static String adminBasic() {
        return "Basic " + Base64.getEncoder().encodeToString((AUTH_USER + ":" + AUTH_PWD).getBytes(StandardCharsets.UTF_8));
    }

    private static HttpEntityEnclosingRequestBase form(HttpEntityEnclosingRequestBase request, String... nameValues) throws Exception {
        List<NameValuePair> params = new ArrayList<NameValuePair>();
        for (int i = 0; i + 1 < nameValues.length; i += 2) {
            params.add(new BasicNameValuePair(nameValues[i], nameValues[i + 1]));
        }
        request.setEntity(new UrlEncodedFormEntity(params));
        return request;
    }

    /** @return the status, the body and the WWW-Authenticate headers of the response */
    private static String[] call(HttpRequestBase request, String authorization) throws IOException {
        if (authorization != null) {
            request.setHeader("Authorization", authorization);
        }
        try (CloseableHttpClient client = HttpClients.createDefault();
             CloseableHttpResponse response = client.execute(request)) {
            StringBuilder challenges = new StringBuilder();
            for (Header header : response.getHeaders("WWW-Authenticate")) {
                challenges.append(header.getValue()).append('\n');
            }
            String body = response.getEntity() == null ? "" : EntityUtils.toString(response.getEntity());
            return new String[] {String.valueOf(response.getStatusLine().getStatusCode()), body, challenges.toString()};
        }
    }

    private static void assertResult(int status, String bodyContains, String[] result) {
        assertEquals(String.valueOf(status), result[0], "unexpected status, body: " + result[1]);
        assertTrue(result[1].contains(bodyContains), "the response should contain \"" + bodyContains + "\": " + result[1]);
    }
}
