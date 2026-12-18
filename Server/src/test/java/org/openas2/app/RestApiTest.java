package org.openas2.app;

import org.apache.commons.lang3.exception.ExceptionUtils;
import org.apache.http.Header;
import org.apache.http.HttpEntity;
import org.apache.http.HttpStatus;
import org.apache.http.NameValuePair;
import org.apache.http.auth.AuthScope;
import org.apache.http.auth.UsernamePasswordCredentials;
import org.apache.http.client.CredentialsProvider;
import org.apache.http.client.entity.UrlEncodedFormEntity;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpGet;
import org.apache.http.client.methods.HttpOptions;
import org.apache.http.client.methods.HttpPost;
import org.apache.http.client.methods.HttpRequestBase;
import org.apache.http.impl.client.BasicCredentialsProvider;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.impl.client.HttpClientBuilder;
import org.apache.http.impl.client.HttpClients;
import org.apache.http.message.BasicNameValuePair;
import org.apache.http.util.EntityUtils;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.junit.jupiter.MockitoExtension;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestInstance.Lifecycle;

import org.openas2.app.BaseServerSetup;
import org.openas2.TestResource;
import org.openas2.TestUtils;
import org.openas2.cmd.processor.restapi.AuditFilter;
import org.openas2.cmd.processor.restapi.AuthenticationRequestFilter;
import org.slf4j.LoggerFactory;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.openas2.util.Properties;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

import static org.hamcrest.CoreMatchers.containsString;
import static org.hamcrest.text.MatchesPattern.matchesPattern;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.nullValue;

@TestInstance(Lifecycle.PER_CLASS)
@ExtendWith(MockitoExtension.class)
@TestMethodOrder(MethodOrderer.MethodName.class)
public class RestApiTest extends BaseServerSetup {
    // private static File openAS2AHome;
    private static OpenAS2Server serverInstance;
    private static String TEST_PARTNER_NAME = "partnerX";
    private static String TEST_PARTNERSHIP_NAME = TEST_PARTNER_NAME + "-partnerA";
    private static CloseableHttpClient httpclient;
    private static String restHostAddr = "http://127.0.0.1:8080";
    private static String baseUrl = restHostAddr + "/api/";
    private static String authUser = "admin";
    // Contains a colon: only the first colon in Basic credentials separates the user ID from the password
    private static String authPwd = "admin:pass";
    private static final String FOREIGN_ORIGIN = "https://attacker.example";
    private static final String ALLOWED_ORIGIN = "https://webui.example:8443";

    @BeforeAll
    public void start_A_Server() throws Exception {
        // Set up some override properties so we can use the standard config in tests
        super.createFileSystemResources(this.getClass().getName());
        String configDirAbsolutePath = configDir.getAbsolutePath();

        FileOutputStream fos = new FileOutputStream(openAS2PropertiesFile);
        fos.write("restapi.command.processor.enabled=true\n".getBytes());
        fos.write(("restapi.command.processor.baseuri=" + restHostAddr + "\n").getBytes());
        fos.write(("restapi.command.processor.userid=" + authUser + "\n").getBytes());
        fos.write(("restapi.command.processor.password=" + authPwd + "\n").getBytes());
        fos.write(("restapi.command.processor.cors_allowed_origins=" + ALLOWED_ORIGIN + "\n").getBytes());
        fos.close();
        System.setProperty(Properties.OPENAS2_PROPERTIES_FILE_PROP, openAS2PropertiesFile.getAbsolutePath());
        try {
            //System.setProperty(OPENAS2_LOG_LEVEL", "TRACE");
            //executorService = Executors.newFixedThreadPool(20);

            RestApiTest.serverInstance = new OpenAS2Server.Builder().run(configDirAbsolutePath + "/config.xml");
        } catch (Throwable e) {
            // aid for debugging JUnit tests
            System.err.println("ERROR occurred: " + ExceptionUtils.getStackTrace(e));
            throw new Exception(e);
        }

    }

    @BeforeAll
    public static void start_B_Client() throws Exception {
        RestApiTest.httpclient = HttpClients.createDefault();
    }

    @AfterAll
    public void tearDown() throws Exception {
        serverInstance.shutdown();
        //    executorService.shutdown();
        System.clearProperty("openas2.properties.file");
        httpclient.close();
    }

    protected CredentialsProvider getCredentials() {
        CredentialsProvider provider = new BasicCredentialsProvider();
        provider.setCredentials(
                AuthScope.ANY,
                new UsernamePasswordCredentials(authUser, authPwd)
        );
        return provider;
    }

    protected String doGet(String uriSuffix, boolean withAuth) throws IOException {
        HttpGet request = new HttpGet(baseUrl + uriSuffix);
        HttpClientBuilder httpClientBuilder = HttpClientBuilder.create();
        if (withAuth) {
            httpClientBuilder = httpClientBuilder.setDefaultCredentialsProvider(getCredentials());
        }
        try (CloseableHttpClient httpClient = httpClientBuilder.build();
            CloseableHttpResponse response = httpClient.execute(request)) {
            HttpEntity entity = response.getEntity();
            return entity != null ? EntityUtils.toString(entity) : "";
        }
    }

    public String doPost(String uriSuffix, boolean withAuth, List<NameValuePair> params) throws IOException {
        final HttpPost httpPost = new HttpPost(baseUrl + uriSuffix);
        httpPost.setEntity(new UrlEncodedFormEntity(params));
        HttpClientBuilder httpClientBuilder = HttpClients.custom();
        if (withAuth) {
            httpClientBuilder = httpClientBuilder.setDefaultCredentialsProvider(getCredentials());
        }
        try (CloseableHttpClient httpClient = httpClientBuilder.build();
            CloseableHttpResponse response = httpClient.execute(httpPost)) {

            final int statusCode = response.getStatusLine().getStatusCode();
            assertThat(statusCode, equalTo(HttpStatus.SC_OK));
            HttpEntity entity = response.getEntity();
            return entity != null ? EntityUtils.toString(entity) : "";
        }
    }
    /*
    @Test
    public void shouldRespondWithVersion() throws Exception {
        String buffer = this.doRequest(new HttpGet("http://127.0.0.1:8080/api/"), true);
        assertThat("Getting API version and server info", buffer, containsString(serverInstance.getSession().getAppTitle()));
    }
    **/

    @Test
    public void shouldRespondWith_A_AccessDenied() throws Exception {
        String buffer = this.doGet("partner/list", false);
        assertThat("Getting Partner List without user/pass", buffer, containsString(AuthenticationRequestFilter.ACCESS_DENIED_ERROR_MSG));

        buffer = this.doGet("partnership/list", false);
        assertThat("Getting Partnership List without user/pass", buffer, containsString(AuthenticationRequestFilter.ACCESS_DENIED_ERROR_MSG));

        buffer = this.doGet("cert/list", false);
        assertThat("Getting Cert List without user/pass", buffer, containsString(AuthenticationRequestFilter.ACCESS_DENIED_ERROR_MSG));
    }

    @Test
    public void shouldRespondWith_B_Partners() throws Exception {
        String buffer = this.doGet("partner/list", true);
        assertThat("Getting Partners API ", buffer.replaceAll("[\\n\\r]+",  ":"), matchesPattern(".*\"type\"[ ]*:[ ]*\"OK\".*\"PartnerA\", \"MyCompany\", \"PartnerB\"[\\s\\S\\n]*"));
    }

    @Test
    public void shouldRespondWith_C_Partnerships() throws Exception {
        String buffer = this.doGet("partnership/list", true);
        assertThat("Getting Partnership API ", buffer.replaceAll("[\\n\\r]+",  ":"), matchesPattern(".*\"type\"[ ]*:[ ]*\"OK\".*\"MyCompany-to-PartnerA\".*"));
    }

    @Test
    public void shouldRespondWith_D_Certs() throws Exception {
        String buffer = this.doGet("cert/list", true);
        assertThat("Getting Certs API ", buffer.replaceAll("[\\n\\r]+",  ":"), matchesPattern(".*\"type\"[ ]*:[ ]*\"OK\".*\"partnera\", \"mycompany\".*"));
    }

    @Test
    public void shouldRespondWith_E_AddPartnerStored() throws Exception {
        List<NameValuePair> params = new ArrayList<NameValuePair>();
        params.add(new BasicNameValuePair("0", TEST_PARTNER_NAME));
        params.add(new BasicNameValuePair("as2_id", "PX_OID"));
        String buffer = this.doPost("partner/add", true, params);
        assertThat("Add partner via API ", buffer.replaceAll("[\\n\\r]+",  ":"), matchesPattern(".*\"type\"[ ]*:[ ]*\"OK\".*\"Stored partnerships\".*"));
    }

    @Test
    public void shouldRespondWith_F_AddPartnerFailed() throws Exception {
        List<NameValuePair> params = new ArrayList<NameValuePair>();
        params.add(new BasicNameValuePair("0", TEST_PARTNER_NAME));
        params.add(new BasicNameValuePair("as2_id", "PX_OID"));
        String buffer = this.doPost("partner/add", true, params);
        assertThat("Add partner fails via API ", buffer.replaceAll("[\\n\\r]+",  ":"), containsString("Partner is defined more than once"));
    }

    @Test
    public void shouldRespondWith_G_AddPartnerShipStored() throws Exception {
        List<NameValuePair> params = new ArrayList<NameValuePair>();
        params.add(new BasicNameValuePair("0", TEST_PARTNERSHIP_NAME));
        params.add(new BasicNameValuePair("1", TEST_PARTNER_NAME)); // the sender
        params.add(new BasicNameValuePair("2", "PartnerA")); // the receiver
        params.add(new BasicNameValuePair("as2_url", "http://my.as2host.io:10080"));
        params.add(new BasicNameValuePair("pollerConfig.enabled", "false"));
        String buffer = this.doPost("partnership/add", true, params);
        assertThat("Add partnership via API ", buffer.replaceAll("[\\n\\r]+",  ":"), matchesPattern(".*\"type\"[ ]*:[ ]*\"OK\".*\"Stored partnerships\".*"));
    }

    @Test
    public void shouldRespondWith_H_DeletePartnershipStored() throws Exception {
        List<NameValuePair> params = new ArrayList<NameValuePair>();
        params.add(new BasicNameValuePair("0", TEST_PARTNERSHIP_NAME));
        String buffer = this.doPost("partnership/delete", true, params);
        assertThat("Delete partnership via API ", buffer.replaceAll("[\\n\\r]+",  ":"), matchesPattern(".*\"type\"[ ]*:[ ]*\"OK\".*\"Stored partnerships\".*"));
    }

    @Test
    public void shouldRespondWith_I_DeletePartnerStored() throws Exception {
        List<NameValuePair> params = new ArrayList<NameValuePair>();
        params.add(new BasicNameValuePair("0", TEST_PARTNER_NAME));
        String buffer = this.doPost("partner/delete", true, params);
        assertThat("Delete partnership via API ", buffer.replaceAll("[\\n\\r]+",  ":"), matchesPattern(".*\"type\"[ ]*:[ ]*\"OK\".*\"Stored partnerships\".*"));
    }

    /** Status, Access-Control-Allow-Origin (or null) and body of one request. */
    private Object[] call(HttpRequestBase request, boolean withAuth) throws IOException {
        HttpClientBuilder httpClientBuilder = HttpClientBuilder.create();
        if (withAuth) {
            httpClientBuilder = httpClientBuilder.setDefaultCredentialsProvider(getCredentials());
        }
        try (CloseableHttpClient httpClient = httpClientBuilder.build();
             CloseableHttpResponse response = httpClient.execute(request)) {
            Header allowOrigin = response.getFirstHeader("Access-Control-Allow-Origin");
            HttpEntity entity = response.getEntity();
            return new Object[] {response.getStatusLine().getStatusCode(), allowOrigin == null ? null : allowOrigin.getValue(),
                    entity != null ? EntityUtils.toString(entity) : ""};
        }
    }

    @Test
    public void shouldRespondWith_J_GetCannotChangeState() throws Exception {
        // A GET can be triggered cross-site by an image tag and the browser replays cached Basic credentials
        Object[] result = call(new HttpGet(baseUrl + "partnership/delete/MyCompany-to-PartnerA"), true);
        assertThat("A state-changing action must be refused on GET", result[0], equalTo(HttpStatus.SC_METHOD_NOT_ALLOWED));
        assertThat("The partnership must still exist", this.doGet("partnership/list", true), containsString("MyCompany-to-PartnerA"));
    }

    @Test
    public void shouldRespondWith_K_ForeignOriginRefused() throws Exception {
        HttpGet get = new HttpGet(baseUrl + "partner/list");
        get.setHeader("Origin", FOREIGN_ORIGIN);
        Object[] result = call(get, true);
        assertThat("A request from a foreign origin must be refused", result[0], equalTo(HttpStatus.SC_FORBIDDEN));
        assertThat("A foreign origin must get no CORS access", result[1], nullValue());

        HttpPost post = new HttpPost(baseUrl + "partnership/delete/MyCompany-to-PartnerA");
        post.setHeader("Origin", FOREIGN_ORIGIN);
        post.setHeader("Content-Type", "application/x-www-form-urlencoded");
        result = call(post, true);
        assertThat("A cross-site form POST must be refused", result[0], equalTo(HttpStatus.SC_FORBIDDEN));
        assertThat("The partnership must still exist", this.doGet("partnership/list", true), containsString("MyCompany-to-PartnerA"));
    }

    @Test
    public void shouldRespondWith_L_ForeignPreflightRefused() throws Exception {
        HttpOptions preflight = new HttpOptions(baseUrl + "partner/list");
        preflight.setHeader("Origin", FOREIGN_ORIGIN);
        preflight.setHeader("Access-Control-Request-Method", "GET");
        preflight.setHeader("Access-Control-Request-Headers", "authorization");
        Object[] result = call(preflight, false);
        assertThat("A preflight from a foreign origin must be refused", result[0], equalTo(HttpStatus.SC_FORBIDDEN));
        assertThat("A foreign origin must get no CORS access", result[1], nullValue());
    }

    @Test
    public void shouldRespondWith_M_AllowedOriginsStillWork() throws Exception {
        HttpOptions preflight = new HttpOptions(baseUrl + "partner/list");
        preflight.setHeader("Origin", ALLOWED_ORIGIN);
        preflight.setHeader("Access-Control-Request-Method", "GET");
        Object[] result = call(preflight, false);
        assertThat("A configured origin must pass the preflight", result[0], equalTo(HttpStatus.SC_OK));
        assertThat(result[1], equalTo(ALLOWED_ORIGIN));

        HttpGet get = new HttpGet(baseUrl + "partner/list");
        get.setHeader("Origin", ALLOWED_ORIGIN);
        result = call(get, true);
        assertThat("A configured origin must be served", result[0], equalTo(HttpStatus.SC_OK));
        assertThat(result[1], equalTo(ALLOWED_ORIGIN));

        HttpGet sameOrigin = new HttpGet(baseUrl + "partner/list");
        sameOrigin.setHeader("Origin", restHostAddr);
        assertThat("The API's own origin must be served", call(sameOrigin, true)[0], equalTo(HttpStatus.SC_OK));
    }

    @Test
    public void shouldRespondWith_N_AuditLogRecordsWhoDidWhat() throws Exception {
        ch.qos.logback.classic.Logger audit = (ch.qos.logback.classic.Logger) LoggerFactory.getLogger(AuditFilter.AUDIT_LOGGER);
        ListAppender<ILoggingEvent> captured = new ListAppender<ILoggingEvent>();
        captured.start();
        audit.addAppender(captured);
        try {
            // Credentials are sent up front: HttpClient's challenge flow would first send each request without them
            assertThat(callWithBasic(new HttpGet(baseUrl + "partner/list"), authUser, authPwd), equalTo(HttpStatus.SC_OK));

            HttpPost duplicate = new HttpPost(baseUrl + "partner/add");
            List<NameValuePair> params = new ArrayList<NameValuePair>();
            params.add(new BasicNameValuePair("0", "PartnerA"));
            params.add(new BasicNameValuePair("as2_id", "SECRET_FORM_VALUE"));
            duplicate.setEntity(new UrlEncodedFormEntity(params));
            assertThat("a command that fails still answers 200", callWithBasic(duplicate, authUser, authPwd), equalTo(HttpStatus.SC_OK));

            assertThat(callWithBasic(new HttpGet(baseUrl + "cert/list"), authUser, "wrong"), equalTo(HttpStatus.SC_UNAUTHORIZED));
            assertThat(callWithBasic(new HttpGet(baseUrl + "cert/list"), null, null), equalTo(HttpStatus.SC_UNAUTHORIZED));
            // An item ID that tries to forge a second entry and extra fields
            callWithBasic(new HttpGet(baseUrl + "partner/view/a%20b%0Auser=forged"), authUser, authPwd);
        } finally {
            audit.detachAppender(captured);
        }

        List<String> lines = new ArrayList<String>();
        for (ILoggingEvent event : captured.list) {
            lines.add(event.getLevel() + " " + event.getFormattedMessage());
        }
        assertThat("one audit line per request: " + lines, lines.size(), equalTo(5));
        assertThat(lines.get(0), equalTo("INFO user=admin auth=basic method=GET resource=partner action=list id=- result=OK status=200"));
        assertThat("a command that fails is recorded as an error even though it answered 200",
                lines.get(1), equalTo("INFO user=admin auth=basic method=POST resource=partner action=add id=- result=ERROR status=200"));
        assertThat("a refused login records the user it offered",
                lines.get(2), equalTo("WARN user=admin auth=- method=GET resource=cert action=list id=- result=UNAUTHENTICATED status=401"));
        assertThat(lines.get(3), equalTo("WARN user=- auth=- method=GET resource=cert action=list id=- result=UNAUTHENTICATED status=401"));
        assertThat("a value from the request cannot add a line or a field",
                lines.get(4), equalTo("INFO user=admin auth=basic method=GET resource=partner action=view id=\"a b_user=forged\" result=ERROR status=200"));
        for (String line : lines) {
            assertThat("form values can hold secrets and must never be logged", line.contains("SECRET_FORM_VALUE"), equalTo(false));
        }
    }

    @Test
    public void shouldRespondWith_O_AuditLogRecordsARequestThatFails() throws Exception {
        ch.qos.logback.classic.Logger audit = (ch.qos.logback.classic.Logger) LoggerFactory.getLogger(AuditFilter.AUDIT_LOGGER);
        ListAppender<ILoggingEvent> captured = new ListAppender<ILoggingEvent>();
        captured.start();
        audit.addAppender(captured);
        int status;
        try {
            // Viewing a certificate that does not exist throws inside the resource rather than returning an error result
            status = callWithBasic(new HttpGet(baseUrl + "cert/view/no_such_alias"), authUser, authPwd);
        } finally {
            audit.detachAppender(captured);
        }
        assertThat("probing for an alias that does not exist must still leave an audit line", captured.list.size(), equalTo(1));
        assertThat(captured.list.get(0).getFormattedMessage(), equalTo(
                "user=admin auth=basic method=GET resource=cert action=view id=no_such_alias result=ERROR status=" + status));
        assertThat("the request should have failed", status, equalTo(HttpStatus.SC_INTERNAL_SERVER_ERROR));

        // Jersey's own errors keep their status rather than becoming a 500
        assertThat(callWithBasic(new HttpGet(restHostAddr + "/api/a/b/c/d/e"), authUser, authPwd), equalTo(HttpStatus.SC_NOT_FOUND));
    }

    /** Sends a request with Basic credentials in the first request (or none if user is null) and returns the status. */
    private int callWithBasic(HttpRequestBase request, String user, String password) throws IOException {
        if (user != null) {
            String token = java.util.Base64.getEncoder().encodeToString((user + ":" + password).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            request.setHeader("Authorization", "Basic " + token);
        }
        try (CloseableHttpClient httpClient = HttpClients.createDefault();
             CloseableHttpResponse response = httpClient.execute(request)) {
            EntityUtils.consume(response.getEntity());
            return response.getStatusLine().getStatusCode();
        }
    }
}
