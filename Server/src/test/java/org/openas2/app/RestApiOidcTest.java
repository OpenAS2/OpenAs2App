package org.openas2.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.Date;
import java.util.List;

import org.apache.commons.lang3.exception.ExceptionUtils;
import org.apache.http.Header;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpGet;
import org.apache.http.client.methods.HttpPost;
import org.apache.http.client.methods.HttpRequestBase;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.impl.client.HttpClients;
import org.apache.http.util.EntityUtils;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestInstance.Lifecycle;
import org.openas2.cmd.processor.restapi.ApiPermissions;
import org.openas2.cmd.processor.restapi.AuditFilter;
import org.openas2.util.Properties;
import org.slf4j.LoggerFactory;

import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

/**
 * Verifies the REST API end to end with OIDC bearer tokens turned on through the properties, alongside the
 * administrator's Basic login: a user's token grants what their roles allow and nothing more, the administrator
 * login keeps working as the fallback, a bad token is refused with a challenge that says so, and the audit log
 * records the user's unchanging ID as well as their name.
 */
@TestInstance(Lifecycle.PER_CLASS)
public class RestApiOidcTest extends BaseServerSetup {

    private static final String REST_HOST = "http://127.0.0.1:8091";
    private static final String BASE_URL = REST_HOST + "/api/";
    private static final String AUDIENCE = "api://openas2-test";

    private OpenAS2Server serverInstance;
    private HttpServer provider;
    private String issuer;
    private RSAKey signingKey;

    @BeforeAll
    public void setUp() throws Exception {
        signingKey = new RSAKeyGenerator(2048).keyID("test-key").generate();
        provider = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        issuer = "http://127.0.0.1:" + provider.getAddress().getPort() + "/realms/test";
        provider.createContext("/realms/test/.well-known/openid-configuration",
                exchange -> respond(exchange, "{\"issuer\":\"" + issuer + "\",\"jwks_uri\":\"" + issuer + "/certs\"}"));
        provider.createContext("/realms/test/certs", exchange -> respond(exchange, new JWKSet(signingKey.toPublicJWK()).toString()));
        provider.start();

        super.createFileSystemResources(this.getClass().getName());
        try (FileOutputStream fos = new FileOutputStream(openAS2PropertiesFile)) {
            fos.write("restapi.command.processor.enabled=true\n".getBytes());
            fos.write(("restapi.command.processor.baseuri=" + REST_HOST + "\n").getBytes());
            fos.write("restapi.command.processor.userid=admin\n".getBytes());
            fos.write("restapi.command.processor.password=admin\n".getBytes());
            fos.write("restapi.command.processor.oidc_enabled=true\n".getBytes());
            fos.write(("restapi.command.processor.oidc_issuer=" + issuer + "\n").getBytes());
            fos.write(("restapi.command.processor.oidc_audience=" + AUDIENCE + "\n").getBytes());
            fos.write("restapi.command.processor.oidc_subject_claim=oid\n".getBytes());
            fos.write((ApiPermissions.ROLE_PROPERTY_PREFIX + "OpenAS2.Reader=partnership:read\n").getBytes());
        }
        System.setProperty(Properties.OPENAS2_PROPERTIES_FILE_PROP, openAS2PropertiesFile.getAbsolutePath());
        try {
            serverInstance = new OpenAS2Server.Builder().run(configDir.getAbsolutePath() + "/config.xml");
        } catch (Throwable e) {
            System.err.println("ERROR occurred: " + ExceptionUtils.getStackTrace(e));
            throw new Exception(e);
        }
    }

    @AfterAll
    public void tearDown() throws Exception {
        try {
            if (serverInstance != null) {
                serverInstance.shutdown();
            }
        } finally {
            provider.stop(0);
            System.clearProperty(Properties.OPENAS2_PROPERTIES_FILE_PROP);
            // The properties are held for the whole JVM: leave no OIDC settings or roles behind for later tests
            Properties.getProperties().keySet().removeIf(key -> key.startsWith("restapi.command.processor.oidc_")
                    || key.startsWith(ApiPermissions.ROLE_PROPERTY_PREFIX));
        }
    }

    @Test
    public void aUsersTokenGrantsWhatTheirRolesAllowAndNothingMore() throws Exception {
        String bearer = "Bearer " + token("OpenAS2.Reader");
        String[] read = call(new HttpGet(BASE_URL + "partnership/list"), bearer);
        assertEquals("200", read[0], read[1]);
        assertTrue(read[1].contains("MyCompany-to-PartnerA"), read[1]);

        String[] delete = call(new HttpPost(BASE_URL + "partnership/delete/MyCompany-to-PartnerA"), bearer);
        assertEquals("403", delete[0], "a reader must not delete: " + delete[1]);
        assertTrue(call(new HttpGet(BASE_URL + "partnership/list"), bearer)[1].contains("MyCompany-to-PartnerA"));
    }

    @Test
    public void theAdministratorLoginStillWorksAlongsideTokens() throws Exception {
        String basic = "Basic " + Base64.getEncoder().encodeToString("admin:admin".getBytes(StandardCharsets.UTF_8));
        assertEquals("200", call(new HttpGet(BASE_URL + "cert/list"), basic)[0]);
    }

    @Test
    public void aBadTokenIsRefusedWithAChallengeSayingSo() throws Exception {
        // Give the token's holder more roles without the provider signing it again
        String[] parts = token("OpenAS2.Reader").split("\\.");
        String payload = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8)
                .replace("\"OpenAS2.Reader\"", "\"OpenAS2.Reader\",\"OpenAS2.Admin\"");
        String tampered = parts[0] + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(payload.getBytes(StandardCharsets.UTF_8))
                + "." + parts[2];
        String[] refused = call(new HttpGet(BASE_URL + "partnership/list"), "Bearer " + tampered);
        assertEquals("401", refused[0]);
        assertTrue(refused[2].contains("error=\"invalid_token\""), "RFC 6750: " + refused[2]);
        assertTrue(refused[2].contains("Basic"), "the administrator login must still be offered: " + refused[2]);
    }

    @Test
    public void aRequestWithoutCredentialsIsOfferedBothSchemesWithoutAnError() throws Exception {
        HttpGet get = new HttpGet(BASE_URL + "partnership/list");
        try (CloseableHttpClient client = HttpClients.createDefault();
             CloseableHttpResponse response = client.execute(get)) {
            EntityUtils.consume(response.getEntity());
            assertEquals(401, response.getStatusLine().getStatusCode());
            StringBuilder challenges = new StringBuilder();
            for (Header header : response.getHeaders("WWW-Authenticate")) {
                challenges.append(header.getValue()).append('\n');
            }
            assertTrue(challenges.toString().contains("Bearer realm=\"OpenAS2\"") && challenges.toString().contains("Basic"),
                    "both ways of authenticating must be offered: " + challenges);
            assertTrue(!challenges.toString().contains("error="), "RFC 6750: no error when no token was sent: " + challenges);
        }
    }

    @Test
    public void theAuditLogRecordsTheUsersUnchangingId() throws Exception {
        ch.qos.logback.classic.Logger audit = (ch.qos.logback.classic.Logger) LoggerFactory.getLogger(AuditFilter.AUDIT_LOGGER);
        ListAppender<ILoggingEvent> captured = new ListAppender<ILoggingEvent>();
        captured.start();
        audit.addAppender(captured);
        try {
            call(new HttpGet(BASE_URL + "partnership/list"), "Bearer " + token("OpenAS2.Reader"));
        } finally {
            audit.detachAppender(captured);
        }
        assertEquals(1, captured.list.size());
        assertEquals("user=jane@example.com sub=11111111-2222-3333-4444-555555555555 auth=oidc method=GET resource=partnership"
                + " action=list id=- result=OK status=200", captured.list.get(0).getFormattedMessage());
    }

    /* ------------------------------------------------------------------------------------- fixtures */

    private String token(String... roles) throws Exception {
        long now = System.currentTimeMillis();
        List<String> roleList = Arrays.asList(roles);
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .issuer(issuer)
                .audience(AUDIENCE)
                .subject("pairwise")
                .claim("oid", "11111111-2222-3333-4444-555555555555")
                .claim("preferred_username", "jane@example.com")
                .claim("roles", roleList)
                .expirationTime(new Date(now + 600000))
                .build();
        SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(signingKey.getKeyID()).type(JOSEObjectType.JWT).build(), claims);
        jwt.sign(new RSASSASigner(signingKey));
        return jwt.serialize();
    }

    /** @return the status, the body and the WWW-Authenticate headers of the response */
    private static String[] call(HttpRequestBase request, String authorization) throws IOException {
        request.setHeader("Authorization", authorization);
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

    private static void respond(HttpExchange exchange, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }
}
