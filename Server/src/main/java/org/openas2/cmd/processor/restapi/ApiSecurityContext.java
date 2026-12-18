package org.openas2.cmd.processor.restapi;

import java.security.Principal;

import jakarta.ws.rs.core.SecurityContext;

/**
 * The security context of an authenticated REST API request.
 * <p>
 * Every authenticated caller is in the role {@value #API_USER_ROLE}, which is what the resource methods require,
 * and what each caller may then do is checked against their permissions. A caller holding every permission is
 * also in the role {@value #ADMIN_ROLE}.
 */
public class ApiSecurityContext implements SecurityContext {

    /** The role of every authenticated caller. */
    public static final String API_USER_ROLE = "API_USER";
    /** The role of a caller holding every permission. */
    public static final String ADMIN_ROLE = "ADMIN";

    private final ApiPrincipal principal;
    private final boolean secure;
    private final String scheme;

    /**
     * @param principal - the authenticated caller
     * @param secure - whether the request was received over https
     * @param scheme - the authentication scheme, for example {@link SecurityContext#BASIC_AUTH}
     */
    public ApiSecurityContext(ApiPrincipal principal, boolean secure, String scheme) {
        this.principal = principal;
        this.secure = secure;
        this.scheme = scheme;
    }

    @Override
    public Principal getUserPrincipal() {
        return principal;
    }

    @Override
    public boolean isUserInRole(String role) {
        if (API_USER_ROLE.equals(role)) {
            return true;
        }
        return ADMIN_ROLE.equals(role) && principal.hasPermission(ApiPermissions.ALL);
    }

    @Override
    public boolean isSecure() {
        return secure;
    }

    @Override
    public String getAuthenticationScheme() {
        return scheme;
    }
}
