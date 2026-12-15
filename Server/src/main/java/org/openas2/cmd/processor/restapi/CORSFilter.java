package org.openas2.cmd.processor.restapi;

import jakarta.annotation.Priority;
import jakarta.ws.rs.Priorities;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.container.ContainerResponseContext;
import jakarta.ws.rs.container.ContainerResponseFilter;
import jakarta.ws.rs.container.PreMatching;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.ext.Provider;
import java.io.IOException;
import java.net.URI;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Cross-origin handling for the REST API.
 * <p>
 * Only origins that are explicitly allowed get CORS headers, and a request carrying any other
 * {@code Origin} is refused before it reaches a command. Reflecting every origin let any web page drive
 * the API from the browser of someone who can reach it (with the default {@code admin/admin}
 * credentials, or credentials the page has obtained), and refusing a foreign {@code Origin} also stops a
 * cross-site form POST, which needs no preflight, from changing state with Basic credentials the
 * browser has cached for the API.
 * <p>
 * Allowed: the API's own origin (its {@code baseuri}) and the comma separated list in the
 * {@value #ALLOWED_ORIGINS_PROP} property (for example the origin the WebUI is served from). {@code *}
 * restores the previous allow-any behaviour and should only be used on a closed network.
 *
 * @author javier munoz (javier@igwtech.net)
 */
@Provider
@PreMatching // like AuthenticationRequestFilter, and with a lower priority so a foreign origin is refused first
@Priority(Priorities.AUTHENTICATION - 100)
public class CORSFilter implements ContainerRequestFilter, ContainerResponseFilter {

    public static final String ALLOWED_ORIGINS_PROP = "restapi.command.processor.cors_allowed_origins";
    static final String FOREIGN_ORIGIN_REFUSED_MSG = "Cross-origin request not allowed";

    private static volatile Set<String> allowedOrigins = Collections.emptySet();
    private static volatile boolean allowAnyOrigin = false;
    private static volatile String ownOrigin = null;

    /**
     * @param commaSeparated - origins such as {@code https://webui.example.com:8443}; {@code *} allows any
     */
    public static void setAllowedOrigins(String commaSeparated) {
        Set<String> origins = new HashSet<String>();
        boolean any = false;
        if (commaSeparated != null) {
            for (String origin : commaSeparated.split(",")) {
                String normalised = normalise(origin);
                if ("*".equals(normalised)) {
                    any = true;
                } else if (!normalised.isEmpty()) {
                    origins.add(normalised);
                }
            }
        }
        allowedOrigins = Collections.unmodifiableSet(origins);
        allowAnyOrigin = any;
    }

    /**
     * @param baseUri - the URI the API is exposed at; requests from that origin are same-origin
     */
    public static void setOwnOrigin(URI baseUri) {
        if (baseUri == null || baseUri.getScheme() == null || baseUri.getHost() == null) {
            ownOrigin = null;
            return;
        }
        ownOrigin = normalise(baseUri.getScheme() + "://" + baseUri.getHost() + (baseUri.getPort() == -1 ? "" : ":" + baseUri.getPort()));
    }

    static boolean isAllowed(String origin) {
        String normalised = normalise(origin);
        return allowAnyOrigin || normalised.equals(ownOrigin) || allowedOrigins.contains(normalised);
    }

    private static String normalise(String origin) {
        String s = origin == null ? "" : origin.trim().toLowerCase(Locale.ROOT);
        while (s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }

    @Override
    public void filter(ContainerRequestContext requestContext) throws IOException {
        String origin = requestContext.getHeaderString("Origin");
        if (origin == null) {
            // Not a cross-origin request from a browser
            return;
        }
        if (!isAllowed(origin)) {
            requestContext.abortWith(Response.status(Response.Status.FORBIDDEN)
                    .entity(FOREIGN_ORIGIN_REFUSED_MSG).type(MediaType.TEXT_PLAIN).build());
            return;
        }
        // Browser does pre-flight CORS checks: answer them here, the CORS headers are added in the
        // response filter below
        if (isPreflightRequest(requestContext)) {
            requestContext.abortWith(Response.ok().build());
        }
    }

    @Override
    public void filter(ContainerRequestContext requestContext, ContainerResponseContext responseContext) throws IOException {
        String origin = requestContext.getHeaderString("Origin");
        // No Origin: not a cross-origin request. A refused origin gets no CORS headers at all.
        if (origin == null || !isAllowed(origin)) {
            return;
        }
        MultivaluedMap<String, Object> headers = responseContext.getHeaders();
        headers.putSingle("Access-Control-Allow-Origin", origin);
        headers.add("Vary", "Origin");
        if (isPreflightRequest(requestContext)) {
            headers.putSingle("Access-Control-Allow-Credentials", true);
            headers.putSingle("Access-Control-Allow-Headers", "X-Requested-With, Content-Type, Authorization");
            headers.putSingle("Access-Control-Allow-Methods", "GET, POST, DELETE, PUT, PATCH, OPTIONS");
            headers.putSingle("Access-Control-Max-Age", 86400);
            responseContext.setStatus(200);
        }
    }

    /**
     * A preflight request is an OPTIONS request with an Origin header.
     */
    private boolean isPreflightRequest(ContainerRequestContext request) {
        return request.getHeaderString("Origin") != null && request.getMethod().equalsIgnoreCase("OPTIONS");
    }

}
