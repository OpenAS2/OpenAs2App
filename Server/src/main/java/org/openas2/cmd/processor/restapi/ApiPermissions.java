package org.openas2.cmd.processor.restapi;

import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import org.openas2.OpenAS2Exception;

/**
 * The permissions that guard the REST API, which permission each command needs, and the roles that grant them.
 * <p>
 * A permission covers reading or changing one kind of object, for example {@code partnership:read} or
 * {@code cert:write}. A role is a named set of permissions, configured as a property such as
 * {@code restapi.command.processor.role.Operator=partnership:read,partnership:write,messages:read}, and a caller
 * whose credentials carry a role gets its permissions. {@value #ALL} grants every permission.
 * <p>
 * A command that is not listed here needs {@value #ALL}, so a command added later is only available to an
 * administrator until it is given a permission of its own.
 */
public final class ApiPermissions {

    /** Grants every permission, including the ones for commands not listed here. */
    public static final String ALL = "*";

    /** The prefix of the properties that define the roles. */
    public static final String ROLE_PROPERTY_PREFIX = "restapi.command.processor.role.";

    public static final String CERT_READ = "cert:read";
    public static final String CERT_WRITE = "cert:write";
    public static final String PARTNER_READ = "partner:read";
    public static final String PARTNER_WRITE = "partner:write";
    public static final String PARTNERSHIP_READ = "partnership:read";
    public static final String PARTNERSHIP_WRITE = "partnership:write";
    public static final String MESSAGES_READ = "messages:read";
    public static final String LOG_WRITE = "log:write";

    /** Every permission a role may grant. */
    public static final Set<String> KNOWN = Collections.unmodifiableSet(new LinkedHashSet<String>(Arrays.asList(
            ALL, CERT_READ, CERT_WRITE, PARTNER_READ, PARTNER_WRITE, PARTNERSHIP_READ, PARTNERSHIP_WRITE, MESSAGES_READ, LOG_WRITE)));

    /** Keyed by "resource action", both lower case. A command mapped to {@link #ALL} is for an administrator only. */
    private static final Map<String, String> COMMANDS;

    static {
        Map<String, String> m = new HashMap<String, String>();
        put(m, "cert", CERT_READ, "list", "view");
        // "update" is the PATCH endpoint, which imports the certificate or key pair over the alias
        put(m, "cert", CERT_WRITE, "importbystream", "delete", "clear", "update");
        /*
         * "import" reads a file named by the caller from the server's own disk, so it is kept for an administrator:
         * a caller who may only manage certificates must upload them (importbystream), not open server files.
         */
        put(m, "cert", ALL, "import");
        put(m, "partner", PARTNER_READ, "list", "view", "filter");
        put(m, "partner", PARTNER_WRITE, "add", "update", "delete");
        put(m, "partnership", PARTNERSHIP_READ, "list", "view");
        put(m, "partnership", PARTNERSHIP_WRITE, "add", "update", "delete", "store", "refresh");
        // "mdn" is the MDN download endpoint
        put(m, "messages", MESSAGES_READ, "list", "view", "mdnpath", "data_charts", "mdn");
        put(m, "log", LOG_WRITE, "setlevel");
        COMMANDS = Collections.unmodifiableMap(m);
    }

    private static volatile Map<String, Set<String>> roles = Collections.emptyMap();

    private ApiPermissions() {
    }

    private static void put(Map<String, String> m, String resource, String permission, String... actions) {
        for (String action : actions) {
            m.put(resource + " " + action, permission);
        }
    }

    /**
     * @param resource - the command group named in the request path, for example "partnership"
     * @param action - the command, for example "list"
     * @return the permission the command needs, or {@link #ALL} if it has none of its own
     */
    public static String required(String resource, String action) {
        if (resource == null || action == null) {
            return ALL;
        }
        String permission = COMMANDS.get(resource.toLowerCase(Locale.ROOT) + " " + action.toLowerCase(Locale.ROOT));
        return permission == null ? ALL : permission;
    }

    /**
     * Reads the roles from the properties whose names start with {@link #ROLE_PROPERTY_PREFIX} and makes them the
     * roles callers are checked against.
     *
     * @param properties - the OpenAS2 properties
     * @throws OpenAS2Exception if a role grants a permission that does not exist, so a typing mistake stops the
     *                          server starting rather than silently granting less than intended
     */
    public static void configureRoles(Map<String, String> properties) throws OpenAS2Exception {
        roles = parseRoles(properties);
    }

    static Map<String, Set<String>> parseRoles(Map<String, String> properties) throws OpenAS2Exception {
        Map<String, Set<String>> parsed = new LinkedHashMap<String, Set<String>>();
        if (properties == null) {
            return parsed;
        }
        for (Map.Entry<String, String> entry : new TreeMap<String, String>(properties).entrySet()) {
            if (!entry.getKey().startsWith(ROLE_PROPERTY_PREFIX)) {
                continue;
            }
            String role = entry.getKey().substring(ROLE_PROPERTY_PREFIX.length());
            if (role.length() == 0) {
                throw new OpenAS2Exception("A REST API role property must name the role after \"" + ROLE_PROPERTY_PREFIX + "\"");
            }
            Set<String> permissions = new LinkedHashSet<String>();
            for (String permission : (entry.getValue() == null ? "" : entry.getValue()).split(",")) {
                String p = permission.trim().toLowerCase(Locale.ROOT);
                if (p.length() == 0) {
                    continue;
                }
                if (!KNOWN.contains(p)) {
                    throw new OpenAS2Exception("The REST API role \"" + role + "\" grants the unknown permission \"" + p
                            + "\". Known permissions: " + String.join(", ", KNOWN));
                }
                permissions.add(p);
            }
            parsed.put(role, Collections.unmodifiableSet(permissions));
        }
        return Collections.unmodifiableMap(parsed);
    }

    /**
     * @param roleNames - the roles a caller's credentials carry; names that are not configured roles are ignored,
     *                  since an identity provider can issue roles meant for other applications
     * @return every permission the configured roles among them grant
     */
    public static Set<String> forRoles(Collection<String> roleNames) {
        Set<String> granted = new TreeSet<String>();
        if (roleNames == null) {
            return granted;
        }
        Map<String, Set<String>> configured = roles;
        for (String role : roleNames) {
            Set<String> permissions = configured.get(role);
            if (permissions != null) {
                granted.addAll(permissions);
            }
        }
        return granted;
    }

    /**
     * @return the configured roles, by name
     */
    public static Map<String, Set<String>> getRoles() {
        return roles;
    }
}
