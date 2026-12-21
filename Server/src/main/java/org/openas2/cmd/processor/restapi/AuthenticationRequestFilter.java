/*
 * To change this license header, choose License Headers in Project Properties.
 * To change this template file, choose Tools | Templates
 * and open the template in the editor.
 */
package org.openas2.cmd.processor.restapi;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.apache.http.HttpHeaders;
import org.openas2.cmd.CommandResult;

import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.container.PreMatching;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;
import jakarta.ws.rs.core.SecurityContext;
import jakarta.ws.rs.ext.Provider;


/**
 * Authenticates every REST API request with the authenticator for the scheme named in its Authorization header.
 * A request with no Authorization header, a scheme no authenticator handles, or credentials the authenticator
 * refuses gets a 401 listing every scheme that is accepted.
 *
 * @author javier
 */
@Provider
@PreMatching
public class AuthenticationRequestFilter implements ContainerRequestFilter {

    private static final String AUTHORIZATION_PROPERTY = "Authorization";
    public static final String ACCESS_DENIED_ERROR_MSG = "You cannot access this resource";
    /** The role of a caller holding every permission. */
    public static final String ADMIN_ROLE = ApiSecurityContext.ADMIN_ROLE;
    private static final CommandResult ERROR_ACCESS_DENIED = new CommandResult(CommandResult.TYPE_ERROR, ACCESS_DENIED_ERROR_MSG);
    private static volatile List<ApiAuthenticator> authenticators = Collections.emptyList();
    private final Logger logger = LoggerFactory.getLogger(AuthenticationRequestFilter.class);


    /**
     * Accepts only the administrator's Basic credentials.
     *
     * @param userId - the administrator's user ID
     * @param password - the administrator's password
     */
    public static void setCredentials(String userId, String password) {
        setAuthenticators(Collections.<ApiAuthenticator>singletonList(new BasicAuthenticator(userId, password)));
    }

    /**
     * @param list - the authenticators to accept, one per scheme
     */
    public static void setAuthenticators(List<ApiAuthenticator> list) {
        authenticators = Collections.unmodifiableList(new ArrayList<ApiAuthenticator>(list));
    }

    /**
     * @return the authenticators currently accepted
     */
    public static List<ApiAuthenticator> getAuthenticators() {
        return authenticators;
    }

    // Response including indication to remote server which schemes to authenticate with
    private void setUnauthorizedResponse(ContainerRequestContext requestContext, List<ApiAuthenticator> accepted, ApiAuthenticator rejecting) {
        Response.ResponseBuilder response = Response.status(Status.UNAUTHORIZED).entity(AuthenticationRequestFilter.ERROR_ACCESS_DENIED);
        for (ApiAuthenticator authenticator : accepted) {
            response.header(HttpHeaders.WWW_AUTHENTICATE, authenticator.getChallenge(authenticator == rejecting, requestContext));
        }
        requestContext.abortWith(response.build());
    }

    @Override
    public void filter(final ContainerRequestContext requestContext) throws IOException {
        List<ApiAuthenticator> accepted = authenticators;
        String header = requestContext.getHeaderString(AUTHORIZATION_PROPERTY);
        String trimmed = header == null ? "" : header.trim();
        // The scheme is case insensitive (RFC 7235) and must be followed by the credentials
        int space = trimmed.indexOf(' ');
        ApiAuthenticator authenticator = null;
        if (space > 0) {
            String scheme = trimmed.substring(0, space).toLowerCase(Locale.ROOT);
            for (ApiAuthenticator candidate : accepted) {
                if (candidate.getScheme().toLowerCase(Locale.ROOT).equals(scheme)) {
                    authenticator = candidate;
                    break;
                }
            }
        }
        if (authenticator == null) {
            setUnauthorizedResponse(requestContext, accepted, null);
            return;
        }
        ApiPrincipal principal = authenticator.authenticate(trimmed.substring(space + 1).trim(), requestContext);
        if (principal == null) {
            setUnauthorizedResponse(requestContext, accepted, authenticator);
            return;
        }
        if (logger.isDebugEnabled()) {
            logger.debug("REST API request from user: " + principal);
        }
        /*
         * The security context is only installed once the credentials have been checked. Installing it first,
         * as an always-ADMIN context, meant anything that looked at it before or instead of this check saw an
         * administrator whatever the request carried.
         */
        boolean secure = requestContext.getUriInfo() != null && requestContext.getUriInfo().getRequestUri() != null
                && "https".equalsIgnoreCase(requestContext.getUriInfo().getRequestUri().getScheme());
        String scheme = authenticator instanceof BasicAuthenticator ? SecurityContext.BASIC_AUTH : authenticator.getScheme();
        requestContext.setSecurityContext(new ApiSecurityContext(principal, secure, scheme));
    }

}
