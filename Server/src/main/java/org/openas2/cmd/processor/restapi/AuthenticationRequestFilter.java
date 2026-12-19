/*
 * To change this license header, choose License Headers in Project Properties.
 * To change this template file, choose Tools | Templates
 * and open the template in the editor.
 */
package org.openas2.cmd.processor.restapi;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.Principal;
import java.util.Base64;
import java.util.Locale;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.apache.http.HttpHeaders;
import org.openas2.cmd.CommandResult;

import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.container.PreMatching;
import jakarta.ws.rs.core.SecurityContext;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;
import jakarta.ws.rs.ext.Provider;


/**
 * Authenticates every REST API request with HTTP Basic credentials checked against the user ID and password
 * configured on the REST command processor.
 *
 * @author javier
 */
@Provider
@PreMatching
public class AuthenticationRequestFilter implements ContainerRequestFilter {

    private static final String AUTHORIZATION_PROPERTY = "Authorization";
    private static final String AUTHENTICATION_SCHEME = "Basic";
    public static final String ACCESS_DENIED_ERROR_MSG = "You cannot access this resource";
    public static final String ADMIN_ROLE = "ADMIN";
    private static final CommandResult ERROR_ACCESS_DENIED = new CommandResult(CommandResult.TYPE_ERROR, ACCESS_DENIED_ERROR_MSG);
    private static volatile String adminUsername;
    private static volatile String adminPassword;
    private final Logger logger = LoggerFactory.getLogger(AuthenticationRequestFilter.class);


    public static void setCredentials(String userId, String password) {
        adminUsername = userId;
        adminPassword = password;
    }

    // Response including indication to remote server which scheme to authenticate with
    private void setUnauthorizedResponse(ContainerRequestContext requestContext) {
        requestContext.abortWith(Response.status(Status.UNAUTHORIZED)
                   .header(HttpHeaders.WWW_AUTHENTICATE, "Basic realm=\"realm\"")
                   .entity(AuthenticationRequestFilter.ERROR_ACCESS_DENIED).build());
    }

    @Override
    public void filter(final ContainerRequestContext requestContext) throws IOException {
        String[] credentials = parseBasicCredentials(requestContext.getHeaderString(AUTHORIZATION_PROPERTY));
        if (credentials == null) {
            setUnauthorizedResponse(requestContext);
            return;
        }
        final String username = credentials[0];
        if (logger.isDebugEnabled()) {
            logger.debug("REST API request from user: " + username);
        }
        if (!isUserAllowed(username, credentials[1])) {
            setUnauthorizedResponse(requestContext);
            return;
        }
        /*
         * The security context is only installed once the credentials have been checked. Installing it first,
         * as an always-ADMIN context, meant anything that looked at it before or instead of this check saw an
         * administrator whatever the request carried.
         */
        final boolean secure = requestContext.getUriInfo() != null && requestContext.getUriInfo().getRequestUri() != null
                && "https".equalsIgnoreCase(requestContext.getUriInfo().getRequestUri().getScheme());
        final ApiPrincipal principal = new ApiPrincipal(username, ApiPrincipal.AUTH_BASIC);
        requestContext.setSecurityContext(new SecurityContext() {
            @Override
            public Principal getUserPrincipal() {
                return new Principal() {
                    @Override
                    public String getName() {
                        return username;
                    }
                };
            }

            @Override
            public boolean isUserInRole(String role) {
                return ADMIN_ROLE.equals(role);
            }

            @Override
            public boolean isSecure() {
               return secure;
            }

            @Override
            public String getAuthenticationScheme() {
               return SecurityContext.BASIC_AUTH;
            }
        });
    }

    /**
     * Extracts the user ID and password from an HTTP Basic Authorization header.
     *
     * @param header - the value of the Authorization header, possibly null
     * @return the user ID and password, or null if the header is missing, uses another scheme or is malformed
     */
    static String[] parseBasicCredentials(String header) {
        if (header == null) {
            return null;
        }
        String trimmed = header.trim();
        // The scheme is case insensitive (RFC 7235) and must be followed by the credentials
        int space = trimmed.indexOf(' ');
        if (space < 0 || !AUTHENTICATION_SCHEME.toLowerCase(Locale.ROOT).equals(trimmed.substring(0, space).toLowerCase(Locale.ROOT))) {
            return null;
        }
        String decoded;
        try {
            decoded = new String(Base64.getDecoder().decode(trimmed.substring(space + 1).trim()), StandardCharsets.UTF_8);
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

    private boolean isUserAllowed(final String username, final String password) {
        String expectedUser = adminUsername;
        String expectedPassword = adminPassword;
        if (expectedUser == null || expectedPassword == null) {
            return false;
        }
        // Compare both in constant time so the response time does not reveal how much of either matched
        boolean userMatches = MessageDigest.isEqual(username.getBytes(StandardCharsets.UTF_8), expectedUser.getBytes(StandardCharsets.UTF_8));
        boolean passwordMatches = MessageDigest.isEqual(password.getBytes(StandardCharsets.UTF_8), expectedPassword.getBytes(StandardCharsets.UTF_8));
        return userMatches && passwordMatches;
    }

}
