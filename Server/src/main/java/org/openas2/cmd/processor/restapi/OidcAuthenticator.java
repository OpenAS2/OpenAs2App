package org.openas2.cmd.processor.restapi;

import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URL;
import java.text.ParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.openas2.OpenAS2Exception;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.jwk.source.JWKSourceBuilder;
import com.nimbusds.jose.proc.BadJOSEException;
import com.nimbusds.jose.proc.DefaultJOSEObjectTypeVerifier;
import com.nimbusds.jose.proc.JWSVerificationKeySelector;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jose.util.DefaultResourceRetriever;
import com.nimbusds.jose.util.JSONObjectUtils;
import com.nimbusds.jose.util.ResourceRetriever;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.JWTParser;
import com.nimbusds.jwt.proc.ConfigurableJWTProcessor;
import com.nimbusds.jwt.proc.DefaultJWTClaimsVerifier;
import com.nimbusds.jwt.proc.DefaultJWTProcessor;
import com.nimbusds.jwt.proc.JWTProcessor;

import jakarta.ws.rs.container.ContainerRequestContext;

/**
 * Authenticates REST API requests that carry an OAuth 2.0 bearer token (RFC 6750) issued by an OpenID Connect
 * provider such as Microsoft Entra ID, Keycloak, Okta or Auth0.
 * <p>
 * The token must be a signed JWT. Its signature is checked against the provider's published keys (found through
 * the provider's discovery document unless {@value #PARAM_JWKS_URI} is set), and its issuer, audience and expiry
 * are checked. The roles it carries in {@value #PARAM_ROLES_CLAIM} are turned into permissions through the roles
 * configured in {@link ApiPermissions}, so OpenAS2 never sees a password and users are managed in the provider.
 * <p>
 * The provider's keys are cached and fetched again when a token names a key that is not in the cache, which is
 * what happens when the provider rotates its keys. If the provider cannot be reached when the server starts, the
 * server still starts and bearer tokens are refused until it can be: the Basic login still works.
 */
public class OidcAuthenticator implements ApiAuthenticator {

    public static final String SCHEME = "Bearer";
    /** How a caller authenticated with a bearer token is reported. */
    public static final String AUTH_OIDC = "oidc";

    public static final String PARAM_ENABLED = "oidc_enabled";
    public static final String PARAM_ISSUER = "oidc_issuer";
    public static final String PARAM_AUDIENCE = "oidc_audience";
    public static final String PARAM_JWKS_URI = "oidc_jwks_uri";
    public static final String PARAM_ROLES_CLAIM = "oidc_roles_claim";
    public static final String PARAM_SUBJECT_CLAIM = "oidc_subject_claim";
    public static final String PARAM_USERNAME_CLAIM = "oidc_username_claim";
    public static final String PARAM_CLOCK_SKEW_SECONDS = "oidc_clock_skew_seconds";

    public static final String DEFAULT_ROLES_CLAIM = "roles";
    public static final String DEFAULT_SUBJECT_CLAIM = "sub";
    public static final String DEFAULT_USERNAME_CLAIM = "preferred_username";
    public static final int DEFAULT_CLOCK_SKEW_SECONDS = 60;

    /** The signature algorithms accepted: asymmetric only, so "none" and HMAC signed tokens are refused. */
    static final Set<JWSAlgorithm> ALGORITHMS = new LinkedHashSet<JWSAlgorithm>(Arrays.asList(
            JWSAlgorithm.RS256, JWSAlgorithm.RS384, JWSAlgorithm.RS512,
            JWSAlgorithm.PS256, JWSAlgorithm.PS384, JWSAlgorithm.PS512,
            JWSAlgorithm.ES256, JWSAlgorithm.ES384, JWSAlgorithm.ES512));

    /** Set on a request whose token could not be checked because the provider's configuration is not loaded. */
    static final String PROVIDER_UNAVAILABLE_PROPERTY = "org.openas2.oidc.providerUnavailable";

    private static final int HTTP_TIMEOUT_MILLIS = 5000;
    private static final int MAX_DOCUMENT_BYTES = 512 * 1024;

    private final Logger logger = LoggerFactory.getLogger(OidcAuthenticator.class);
    private final String issuer;
    private final Set<String> audiences;
    private final String jwksUri;
    private final List<String> rolesClaims;
    private final String subjectClaim;
    private final String usernameClaim;
    private final int clockSkewSeconds;
    private final ResourceRetriever retriever = new DefaultResourceRetriever(HTTP_TIMEOUT_MILLIS, HTTP_TIMEOUT_MILLIS, MAX_DOCUMENT_BYTES);

    private volatile JWTProcessor<SecurityContext> processor;
    private long lastSetupAttempt;
    /** How long to wait before trying again to load a provider configuration that could not be loaded. */
    long setupRetryMillis = 30000;

    /**
     * @param settings - the OIDC settings, keyed by the PARAM_ names of this class
     * @throws OpenAS2Exception if the issuer or audience is missing or a setting is not valid
     */
    public OidcAuthenticator(Map<String, String> settings) throws OpenAS2Exception {
        issuer = trimToNull(settings.get(PARAM_ISSUER));
        if (issuer == null) {
            throw new OpenAS2Exception("OIDC is enabled for the REST API but " + PARAM_ISSUER + " is not set");
        }
        audiences = new LinkedHashSet<String>(split(settings.get(PARAM_AUDIENCE)));
        if (audiences.isEmpty()) {
            // Without an audience a token issued to any application registered with the provider would be accepted
            throw new OpenAS2Exception("OIDC is enabled for the REST API but " + PARAM_AUDIENCE + " is not set");
        }
        jwksUri = trimToNull(settings.get(PARAM_JWKS_URI));
        // Fail at startup on a setting that can never work rather than on every request
        toUrl(issuer);
        if (jwksUri != null) {
            toUrl(jwksUri);
        }
        String roles = trimToNull(settings.get(PARAM_ROLES_CLAIM));
        rolesClaims = split(roles == null ? DEFAULT_ROLES_CLAIM : roles);
        String subject = trimToNull(settings.get(PARAM_SUBJECT_CLAIM));
        subjectClaim = subject == null ? DEFAULT_SUBJECT_CLAIM : subject;
        String username = trimToNull(settings.get(PARAM_USERNAME_CLAIM));
        usernameClaim = username == null ? DEFAULT_USERNAME_CLAIM : username;
        String skew = trimToNull(settings.get(PARAM_CLOCK_SKEW_SECONDS));
        try {
            clockSkewSeconds = skew == null ? DEFAULT_CLOCK_SKEW_SECONDS : Integer.parseInt(skew);
        } catch (NumberFormatException e) {
            throw new OpenAS2Exception(PARAM_CLOCK_SKEW_SECONDS + " must be a number of seconds: " + skew, e);
        }
        if (clockSkewSeconds < 0) {
            throw new OpenAS2Exception(PARAM_CLOCK_SKEW_SECONDS + " cannot be negative: " + skew);
        }
    }

    /**
     * Loads the provider's configuration so the first request does not wait for it. A failure is logged and
     * loading is tried again on a later request.
     */
    public void start() {
        processor();
    }

    @Override
    public String getScheme() {
        return SCHEME;
    }

    @Override
    public String getChallenge() {
        return "Bearer realm=\"OpenAS2\"";
    }

    @Override
    public String getChallenge(boolean credentialsRejected, ContainerRequestContext request) {
        /*
         * RFC 6750 section 3.1: say why a token that was presented was refused. Not when the provider's configuration
         * is not loaded, since the token may be fine and invalid_token makes clients fetch a new one and retry.
         */
        boolean unavailable = request != null && Boolean.TRUE.equals(request.getProperty(PROVIDER_UNAVAILABLE_PROPERTY));
        return credentialsRejected && !unavailable ? "Bearer realm=\"OpenAS2\", error=\"invalid_token\"" : getChallenge();
    }

    @Override
    public ApiPrincipal authenticate(String credentials, ContainerRequestContext request) {
        JWTProcessor<SecurityContext> p = processor();
        if (p == null) {
            request.setProperty(PROVIDER_UNAVAILABLE_PROPERTY, Boolean.TRUE);
            logger.warn("Refused a bearer token because the configuration of the OIDC provider " + issuer + " is not loaded");
            return null;
        }
        JWTClaimsSet claims;
        try {
            claims = p.process(credentials, null);
        } catch (ParseException | BadJOSEException | JOSEException e) {
            String offered = unverifiedUser(credentials);
            if (offered != null) {
                request.setProperty(AuditFilter.ATTEMPTED_USER_PROPERTY, offered);
            }
            // The user name comes from a token nothing has verified, so it is escaped before it goes into the log
            logger.warn("Refused a bearer token" + (offered == null ? "" : " naming the user " + AuditFilter.value(offered)) + ": "
                    + AuditFilter.value(org.openas2.util.Logging.getExceptionMsg(e)));
            return null;
        }
        String subject = claimAsString(claims, subjectClaim);
        if (subject == null) {
            logger.warn("Refused a bearer token without the " + subjectClaim + " claim that identifies the caller");
            return null;
        }
        String username = claimAsString(claims, usernameClaim);
        if (username == null) {
            // Tokens issued to an application rather than a person usually have no user name
            username = subject;
        }
        Set<String> roles = new LinkedHashSet<String>();
        for (String claim : rolesClaims) {
            roles.addAll(claimAsStrings(claims, claim));
        }
        return new ApiPrincipal(username, AUTH_OIDC, ApiPermissions.forRoles(roles), subject);
    }

    /**
     * @return the token processor, loading the provider's configuration first if it is not loaded yet and the last
     *         attempt was long enough ago, or null if it cannot be loaded
     */
    JWTProcessor<SecurityContext> processor() {
        JWTProcessor<SecurityContext> p = processor;
        if (p != null) {
            return p;
        }
        synchronized (this) {
            if (processor != null) {
                return processor;
            }
            long now = System.currentTimeMillis();
            if (lastSetupAttempt != 0 && now - lastSetupAttempt < setupRetryMillis) {
                return null;
            }
            lastSetupAttempt = now;
            try {
                processor = buildProcessor();
            } catch (IOException | ParseException | OpenAS2Exception e) {
                logger.error("Could not load the configuration of the OIDC provider " + issuer + ": "
                        + org.openas2.util.Logging.getExceptionMsg(e) + ". Bearer tokens are refused until it loads, which is tried"
                        + " again on the first bearer token received after " + (setupRetryMillis / 1000) + " seconds.");
            }
            return processor;
        }
    }

    private JWTProcessor<SecurityContext> buildProcessor() throws IOException, ParseException, OpenAS2Exception {
        URL keys = toUrl(jwksUri == null ? discoverJwksUri() : jwksUri);
        JWKSource<SecurityContext> keySource = JWKSourceBuilder.<SecurityContext>create(keys, retriever)
                .cache(true)
                .rateLimited(true)
                // Keep verifying with the cached keys through a short provider outage
                .outageTolerant(true)
                .build();
        ConfigurableJWTProcessor<SecurityContext> p = new DefaultJWTProcessor<SecurityContext>();
        p.setJWSKeySelector(new JWSVerificationKeySelector<SecurityContext>(ALGORITHMS, keySource));
        // "JWT" and "at+jwt" (RFC 9068) are the types access tokens are issued with; many providers set none
        p.setJWSTypeVerifier(new DefaultJOSEObjectTypeVerifier<SecurityContext>(
                JOSEObjectType.JWT, new JOSEObjectType("at+jwt"), new JOSEObjectType("application/at+jwt"), null));
        DefaultJWTClaimsVerifier<SecurityContext> claimsVerifier = new DefaultJWTClaimsVerifier<SecurityContext>(
                audiences, new JWTClaimsSet.Builder().issuer(issuer).build(), new HashSet<String>(Arrays.asList("exp", "iss")), null);
        claimsVerifier.setMaxClockSkew(clockSkewSeconds);
        p.setJWTClaimsSetVerifier(claimsVerifier);
        logger.info("REST API accepts bearer tokens from the OIDC provider " + issuer + " with keys from " + keys);
        return p;
    }

    /** Reads the provider's keys location from its OpenID Connect discovery document. */
    private String discoverJwksUri() throws IOException, ParseException, OpenAS2Exception {
        String base = issuer.endsWith("/") ? issuer.substring(0, issuer.length() - 1) : issuer;
        URL discovery = toUrl(base + "/.well-known/openid-configuration");
        Map<String, Object> doc = JSONObjectUtils.parse(retriever.retrieveResource(discovery).getContent());
        // OpenID Connect Discovery 1.0 section 4.3: the document must be for the issuer it was fetched for
        String documentIssuer = JSONObjectUtils.getString(doc, "issuer");
        if (!issuer.equals(documentIssuer)) {
            throw new OpenAS2Exception("the discovery document at " + discovery + " is for the issuer " + documentIssuer
                    + ", not " + issuer);
        }
        String uri = JSONObjectUtils.getString(doc, "jwks_uri");
        if (uri == null) {
            throw new OpenAS2Exception("the discovery document at " + discovery + " has no jwks_uri");
        }
        return uri;
    }

    /** The user a refused token claims to be, for the audit log. Nothing about the token has been verified. */
    private String unverifiedUser(String token) {
        try {
            JWTClaimsSet claims = JWTParser.parse(token).getJWTClaimsSet();
            String name = claimAsString(claims, usernameClaim);
            return name == null ? claimAsString(claims, subjectClaim) : name;
        } catch (ParseException | RuntimeException e) {
            return null;
        }
    }

    /**
     * Finds a claim by name, or by a dotted path into nested objects such as Keycloak's "realm_access.roles".
     */
    static Object claim(JWTClaimsSet claims, String path) {
        Object direct = claims.getClaim(path);
        if (direct != null || !path.contains(".")) {
            return direct;
        }
        Object current = claims.getClaims();
        for (String part : path.split("\\.")) {
            if (!(current instanceof Map)) {
                return null;
            }
            current = ((Map<?, ?>) current).get(part);
        }
        return current;
    }

    static String claimAsString(JWTClaimsSet claims, String path) {
        Object value = claim(claims, path);
        if (value == null) {
            return null;
        }
        String s = value.toString().trim();
        return s.length() == 0 ? null : s;
    }

    /**
     * A claim as a list of values: an array, or for the OAuth scope claims ("scp", "scope") a string of values
     * separated by spaces. Any other string is one value: splitting free text would let a claim the user can edit
     * (a profile field, say) produce a role name it does not contain as a whole.
     */
    static List<String> claimAsStrings(JWTClaimsSet claims, String path) {
        Object value = claim(claims, path);
        List<String> values = new ArrayList<String>();
        if (value instanceof Collection) {
            for (Object item : (Collection<?>) value) {
                if (item != null && item.toString().trim().length() > 0) {
                    values.add(item.toString().trim());
                }
            }
        } else if (value != null) {
            String name = path.substring(path.lastIndexOf('.') + 1);
            if ("scp".equals(name) || "scope".equals(name)) {
                for (String item : value.toString().trim().split("\\s+")) {
                    if (item.length() > 0) {
                        values.add(item);
                    }
                }
            } else if (value.toString().trim().length() > 0) {
                values.add(value.toString().trim());
            }
        }
        return values;
    }

    private static URL toUrl(String s) throws OpenAS2Exception {
        URL url;
        try {
            url = URI.create(s).toURL();
        } catch (IllegalArgumentException | MalformedURLException e) {
            throw new OpenAS2Exception("Not a valid URL for the OIDC provider: " + s, e);
        }
        /*
         * The signing keys decide whose tokens are trusted, so they must not be fetched over a connection anyone on
         * the network path could change. Plain http is only accepted for a provider on this machine.
         */
        if (!"https".equalsIgnoreCase(url.getProtocol()) && !isLoopback(url.getHost())) {
            throw new OpenAS2Exception("The OIDC provider must be reached over https: " + s);
        }
        return url;
    }

    private static boolean isLoopback(String host) {
        return "localhost".equalsIgnoreCase(host) || "127.0.0.1".equals(host) || "[::1]".equals(host) || "::1".equals(host);
    }

    private static String trimToNull(String s) {
        if (s == null) {
            return null;
        }
        String t = s.trim();
        return t.length() == 0 ? null : t;
    }

    private static List<String> split(String s) {
        List<String> values = new ArrayList<String>();
        if (s != null) {
            for (String item : s.split(",")) {
                if (item.trim().length() > 0) {
                    values.add(item.trim());
                }
            }
        }
        return values;
    }
}
