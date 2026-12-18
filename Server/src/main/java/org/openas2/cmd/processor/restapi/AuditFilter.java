package org.openas2.cmd.processor.restapi;

import java.io.IOException;
import java.security.Principal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.openas2.cmd.CommandResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import jakarta.annotation.Priority;
import jakarta.ws.rs.Priorities;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerResponseContext;
import jakarta.ws.rs.container.ContainerResponseFilter;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.SecurityContext;
import jakarta.ws.rs.ext.Provider;

/**
 * Writes one line to the audit log for every REST API request: who made it, how they authenticated, what they
 * asked for and whether it worked.
 * <p>
 * The lines go to their own logger, {@value #AUDIT_LOGGER}, so they can be sent to a separate file or a log
 * collector with an appender of their own. Only the request's method and path are recorded, never its form
 * fields or query values, since those can carry passwords and keys.
 * <p>
 * A response filter sees every request that reaches the API, including the ones refused before they reach a
 * resource method (no credentials, a foreign origin), so nothing is missed by an endpoint that builds its
 * response differently from the others.
 */
@Provider
@Priority(Priorities.USER)
public class AuditFilter implements ContainerResponseFilter {

    /** The name of the logger the audit lines are written to. */
    public static final String AUDIT_LOGGER = "OpenAS2.audit";

    /**
     * The request property a resource method sets to the type of the {@link CommandResult} it returned, since a
     * command that fails still answers with HTTP 200.
     */
    public static final String RESULT_TYPE_PROPERTY = "org.openas2.audit.resultType";

    /** The request property the authentication filter sets to the user name a refused request offered. */
    public static final String ATTEMPTED_USER_PROPERTY = "org.openas2.audit.attemptedUser";

    public static final String RESULT_OK = "OK";
    public static final String RESULT_ERROR = "ERROR";
    public static final String RESULT_UNAUTHENTICATED = "UNAUTHENTICATED";
    public static final String RESULT_DENIED = "DENIED";

    private static final Logger AUDIT = LoggerFactory.getLogger(AUDIT_LOGGER);

    @Override
    public void filter(ContainerRequestContext request, ContainerResponseContext response) throws IOException {
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            // A CORS preflight carries no credentials and runs nothing
            return;
        }
        int status = response.getStatus();
        String result = result(request, status);
        String line = "user=" + value(user(request)) + subject(request) + " auth=" + value(authMethod(request))
                + " method=" + value(request.getMethod()) + " " + target(request)
                + " result=" + result + " status=" + status;
        if (RESULT_UNAUTHENTICATED.equals(result) || RESULT_DENIED.equals(result)) {
            AUDIT.warn(line);
        } else {
            AUDIT.info(line);
        }
    }

    private static String result(ContainerRequestContext request, int status) {
        if (status == 401) {
            return RESULT_UNAUTHENTICATED;
        }
        if (status == 403) {
            return RESULT_DENIED;
        }
        if (status >= 400) {
            return RESULT_ERROR;
        }
        Object type = request.getProperty(RESULT_TYPE_PROPERTY);
        if (type != null && !CommandResult.TYPE_OK.equals(type)) {
            return RESULT_ERROR;
        }
        return RESULT_OK;
    }

    private static String user(ContainerRequestContext request) {
        SecurityContext context = request.getSecurityContext();
        Principal principal = context == null ? null : context.getUserPrincipal();
        if (principal instanceof ApiPrincipal) {
            return principal.getName();
        }
        Object attempted = request.getProperty(ATTEMPTED_USER_PROPERTY);
        return attempted == null ? "-" : attempted.toString();
    }

    /**
     * The caller's unchanging identifier, when it is not the user name: a user name can be changed or reused but
     * the subject (for example the object ID of an Entra user) cannot.
     */
    private static String subject(ContainerRequestContext request) {
        SecurityContext context = request.getSecurityContext();
        Principal principal = context == null ? null : context.getUserPrincipal();
        if (principal instanceof ApiPrincipal) {
            ApiPrincipal caller = (ApiPrincipal) principal;
            if (caller.getSubject() != null && !caller.getSubject().equals(caller.getName())) {
                return " sub=" + value(caller.getSubject());
            }
        }
        return "";
    }

    private static String authMethod(ContainerRequestContext request) {
        SecurityContext context = request.getSecurityContext();
        Principal principal = context == null ? null : context.getUserPrincipal();
        return principal instanceof ApiPrincipal ? ((ApiPrincipal) principal).getAuthMethod() : "-";
    }

    /**
     * Describes what the request asked for as resource, action and item. A request that reached a resource
     * method has these as path parameters; one refused before matching only has its path.
     */
    private static String target(ContainerRequestContext request) {
        MultivaluedMap<String, String> params = request.getUriInfo().getPathParameters();
        String resource = params.getFirst("resource");
        String action = params.getFirst("action");
        String id = params.containsKey("msgId") ? params.getFirst("msgId") : params.getFirst("id");
        if (resource == null && params.containsKey("msgId")) {
            resource = "messages";
            action = "mdn";
        }
        if (resource == null) {
            // Not matched to a resource method (refused before matching): take the parts of the path
            List<String> segments = new ArrayList<String>();
            for (String segment : request.getUriInfo().getPath(true).split("/")) {
                if (segment.length() > 0) {
                    segments.add(segment);
                }
            }
            int start = !segments.isEmpty() && "api".equals(segments.get(0)) ? 1 : 0;
            resource = segments.size() > start ? segments.get(start) : null;
            action = segments.size() > start + 1 ? segments.get(start + 1) : null;
            id = segments.size() > start + 2 ? segments.get(start + 2) : null;
        } else if (action == null || action.length() == 0) {
            // The PATCH, PUT and DELETE endpoints name the action by their method
            action = actionForMethod(request.getMethod());
        }
        if (action != null && action.startsWith("/")) {
            action = action.substring(1);
        }
        if (id != null && id.startsWith("/")) {
            id = id.substring(1);
        }
        return "resource=" + value(resource) + " action=" + value(action) + " id=" + value(id);
    }

    private static String actionForMethod(String method) {
        switch (method.toUpperCase(Locale.ROOT)) {
            case "PATCH":
                return "update";
            case "PUT":
                return "add";
            case "DELETE":
                return "delete";
            default:
                return null;
        }
    }

    /**
     * Formats a value so a line can always be split back into its fields: anything that comes from the
     * request (the user name, the item ID) could otherwise contain a line break to forge another entry, or a
     * space or quote to forge another field.
     */
    static String value(String raw) {
        if (raw == null || raw.length() == 0) {
            return "-";
        }
        StringBuilder sb = new StringBuilder(raw.length());
        boolean quote = false;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (Character.isISOControl(c)) {
                sb.append('_');
            } else if (c == '"' || c == '\\') {
                sb.append('\\').append(c);
                quote = true;
            } else {
                if (c == ' ' || c == '=') {
                    quote = true;
                }
                sb.append(c);
            }
        }
        return quote ? "\"" + sb + "\"" : sb.toString();
    }
}
