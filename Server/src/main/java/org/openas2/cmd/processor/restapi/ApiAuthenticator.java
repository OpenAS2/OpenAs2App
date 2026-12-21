package org.openas2.cmd.processor.restapi;

import jakarta.ws.rs.container.ContainerRequestContext;

/**
 * Checks the credentials of one HTTP authentication scheme (the first word of the Authorization header) and
 * says who the caller is and what they may do.
 */
public interface ApiAuthenticator {

    /**
     * @return the scheme this authenticator handles, for example "Basic", matched without regard to case
     */
    String getScheme();

    /**
     * @return the WWW-Authenticate challenge to send with a 401, telling the client how to authenticate
     */
    String getChallenge();

    /**
     * @param credentialsRejected - true if the request carried credentials of this scheme that were refused
     * @param request - the refused request, which {@link #authenticate} may have noted something on
     * @return the WWW-Authenticate challenge to send with a 401, which may say why the credentials were refused
     */
    default String getChallenge(boolean credentialsRejected, ContainerRequestContext request) {
        return getChallenge();
    }

    /**
     * @param credentials - what follows the scheme in the Authorization header, trimmed
     * @param request - the request, so an authenticator can record what a refused caller offered
     * @return the caller, or null if the credentials are malformed or not valid
     */
    ApiPrincipal authenticate(String credentials, ContainerRequestContext request);
}
