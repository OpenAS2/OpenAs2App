package org.openas2.cmd.processor.restapi;

import java.security.Principal;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * The caller of a REST API request once it has been authenticated: who they are, how they proved it and what
 * they are allowed to do, so each request can be checked against its permissions and the audit log can say
 * who did what.
 */
public class ApiPrincipal implements Principal {

    /** Authenticated with the user ID and password configured on the REST command processor. */
    public static final String AUTH_BASIC = "basic";

    private final String name;
    private final String authMethod;
    private final Set<String> permissions;

    /**
     * @param name - the user name to report, as supplied by the authentication method
     * @param authMethod - how the caller authenticated, for example {@link #AUTH_BASIC}
     * @param permissions - the permissions granted, as named in {@link ApiPermissions}
     */
    public ApiPrincipal(String name, String authMethod, Set<String> permissions) {
        this.name = name;
        this.authMethod = authMethod;
        this.permissions = Collections.unmodifiableSet(new LinkedHashSet<String>(permissions));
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

    /**
     * @return the permissions granted to the caller
     */
    public Set<String> getPermissions() {
        return permissions;
    }

    /**
     * @param permission - the permission an action needs, as returned by {@link ApiPermissions#required}
     * @return true if the caller holds that permission or every permission
     */
    public boolean hasPermission(String permission) {
        return permissions.contains(ApiPermissions.ALL) || permissions.contains(permission);
    }

    @Override
    public String toString() {
        return name + " (" + authMethod + ")";
    }
}
