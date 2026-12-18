package org.openas2.cmd.processor.restapi;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Collections;

import jakarta.ws.rs.container.ContainerRequestContext;

/**
 * Checks HTTP Basic credentials against the user ID and password configured on the REST command processor. That
 * user is the administrator and holds every permission.
 */
public class BasicAuthenticator implements ApiAuthenticator {

    public static final String SCHEME = "Basic";

    private final String userId;
    private final String password;

    /**
     * @param userId - the administrator's user ID
     * @param password - the administrator's password
     */
    public BasicAuthenticator(String userId, String password) {
        this.userId = userId;
        this.password = password;
    }

    @Override
    public String getScheme() {
        return SCHEME;
    }

    @Override
    public String getChallenge() {
        return "Basic realm=\"realm\"";
    }

    @Override
    public ApiPrincipal authenticate(String credentials, ContainerRequestContext request) {
        String[] parsed = parseCredentials(credentials);
        if (parsed == null) {
            return null;
        }
        if (!matches(parsed[0], parsed[1])) {
            request.setProperty(AuditFilter.ATTEMPTED_USER_PROPERTY, parsed[0]);
            return null;
        }
        return new ApiPrincipal(parsed[0], ApiPrincipal.AUTH_BASIC, Collections.singleton(ApiPermissions.ALL));
    }

    /**
     * Extracts the user ID and password from the Base64 credentials of an HTTP Basic Authorization header.
     *
     * @param credentials - what follows "Basic " in the header
     * @return the user ID and password, or null if the credentials are malformed
     */
    static String[] parseCredentials(String credentials) {
        if (credentials == null) {
            return null;
        }
        String decoded;
        try {
            decoded = new String(Base64.getDecoder().decode(credentials.trim()), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return null;
        }
        /*
         * Only the first colon separates the user ID from the password (RFC 7617): a user ID cannot contain one
         * but a password can. Splitting on every colon rejected any password that contained one.
         */
        int colon = decoded.indexOf(':');
        if (colon < 1 || colon == decoded.length() - 1) {
            return null;
        }
        return new String[] {decoded.substring(0, colon), decoded.substring(colon + 1)};
    }

    private boolean matches(String suppliedUser, String suppliedPassword) {
        if (userId == null || password == null) {
            return false;
        }
        // Compare both in constant time so the response time does not reveal how much of either matched
        boolean userMatches = MessageDigest.isEqual(suppliedUser.getBytes(StandardCharsets.UTF_8), userId.getBytes(StandardCharsets.UTF_8));
        boolean passwordMatches = MessageDigest.isEqual(suppliedPassword.getBytes(StandardCharsets.UTF_8), password.getBytes(StandardCharsets.UTF_8));
        return userMatches && passwordMatches;
    }
}
