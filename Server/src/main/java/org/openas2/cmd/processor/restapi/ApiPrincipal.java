package org.openas2.cmd.processor.restapi;

import java.security.Principal;

/**
 * The caller of a REST API request once it has been authenticated: who they are and how they proved it, so
 * the audit log can say who did what.
 */
public class ApiPrincipal implements Principal {

    /** Authenticated with the user ID and password configured on the REST command processor. */
    public static final String AUTH_BASIC = "basic";

    private final String name;
    private final String authMethod;

    /**
     * @param name - the user name to report, as supplied by the authentication method
     * @param authMethod - how the caller authenticated, for example {@link #AUTH_BASIC}
     */
    public ApiPrincipal(String name, String authMethod) {
        this.name = name;
        this.authMethod = authMethod;
    }

    @Override
    public String getName() {
        return name;
    }

    /**
     * @return how the caller authenticated, for example {@link #AUTH_BASIC}
     */
    public String getAuthMethod() {
        return authMethod;
    }

    @Override
    public String toString() {
        return name + " (" + authMethod + ")";
    }
}
