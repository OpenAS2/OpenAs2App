package org.openas2.cmd.processor.restapi;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import javax.xml.parsers.DocumentBuilderFactory;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.openas2.OpenAS2Exception;
import org.openas2.cmd.BaseCommand;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/**
 * Verifies which permission each REST API command needs and how roles grant them.
 * <p>
 * The API had one administrator who could do everything. Callers can now hold only some permissions, so every
 * command must need the right one: a read must not need a write permission or the other way round, and a
 * command nobody has given a permission must be refused to everyone but an administrator rather than be open
 * to all.
 */
public class ApiPermissionsTest {

    @AfterEach
    public void tearDown() throws Exception {
        ApiPermissions.configureRoles(Collections.<String, String>emptyMap());
    }

    /** Commands deliberately kept for an administrator, with the reason. */
    private static final Set<String> ADMIN_ONLY = Set.of(
            // reads a file named by the caller from the server's disk
            "cert import");

    @Test
    public void everyShippedCommandHasAPermissionOfItsOwn() throws Exception {
        // A command added to commands.xml without a permission would only be usable by an administrator
        Document doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(new File("src/config/commands.xml"));
        NodeList groups = doc.getElementsByTagName("multicommand");
        int checked = 0;
        for (int i = 0; i < groups.getLength(); i++) {
            Element group = (Element) groups.item(i);
            NodeList commands = group.getElementsByTagName("command");
            for (int j = 0; j < commands.getLength(); j++) {
                String className = ((Element) commands.item(j)).getAttribute("classname");
                BaseCommand command = (BaseCommand) Class.forName(className).getDeclaredConstructor().newInstance();
                String required = ApiPermissions.required(group.getAttribute("name"), command.getDefaultName());
                if (ADMIN_ONLY.contains(group.getAttribute("name") + " " + command.getDefaultName())) {
                    assertEquals(ApiPermissions.ALL, required, className + " must stay for an administrator only");
                    checked++;
                    continue;
                }
                assertNotEquals(ApiPermissions.ALL, required,
                        group.getAttribute("name") + " " + command.getDefaultName() + " (" + className + ") has no permission of its own");
                assertTrue(required.startsWith(group.getAttribute("name") + ":"),
                        "a command must need a permission on its own kind of object: " + className + " needs " + required);
                checked++;
            }
        }
        assertTrue(checked > 20, "the shipped commands.xml should declare the commands, found " + checked);
    }

    @Test
    public void readsNeedAReadPermissionAndChangesAWritePermission() {
        assertEquals(ApiPermissions.PARTNERSHIP_READ, ApiPermissions.required("partnership", "list"));
        assertEquals(ApiPermissions.PARTNERSHIP_READ, ApiPermissions.required("partnership", "view"));
        for (String change : Arrays.asList("add", "update", "delete", "store", "refresh")) {
            assertEquals(ApiPermissions.PARTNERSHIP_WRITE, ApiPermissions.required("partnership", change), change);
        }
        assertEquals(ApiPermissions.PARTNER_READ, ApiPermissions.required("partner", "filter"));
        assertEquals(ApiPermissions.CERT_WRITE, ApiPermissions.required("cert", "clear"));
        assertEquals(ApiPermissions.CERT_WRITE, ApiPermissions.required("cert", "importbystream"), "uploading a certificate");
        assertEquals(ApiPermissions.ALL, ApiPermissions.required("cert", "import"), "opening a file on the server");
        assertEquals(ApiPermissions.CERT_WRITE, ApiPermissions.required("cert", "update"), "PATCH replaces a certificate");
        assertEquals(ApiPermissions.MESSAGES_READ, ApiPermissions.required("messages", "mdn"), "the MDN download");
        assertEquals(ApiPermissions.LOG_WRITE, ApiPermissions.required("log", "setlevel"));
    }

    @Test
    public void commandsAreMatchedWithoutRegardToCase() {
        assertEquals(ApiPermissions.PARTNER_WRITE, ApiPermissions.required("Partner", "DELETE"));
    }

    @Test
    public void aCommandWithoutAPermissionOfItsOwnNeedsEveryPermission() {
        assertEquals(ApiPermissions.ALL, ApiPermissions.required("partnership", "somethingnew"));
        assertEquals(ApiPermissions.ALL, ApiPermissions.required("nosuchresource", "list"));
        assertEquals(ApiPermissions.ALL, ApiPermissions.required(null, "list"));
        assertEquals(ApiPermissions.ALL, ApiPermissions.required("partner", null));
    }

    @Test
    public void rolesAreReadFromTheirProperties() throws Exception {
        Map<String, String> props = new HashMap<String, String>();
        props.put(ApiPermissions.ROLE_PROPERTY_PREFIX + "OpenAS2.Reader", "partner:read, Partnership:Read ,");
        props.put(ApiPermissions.ROLE_PROPERTY_PREFIX + "Admin", "*");
        props.put("restapi.command.processor.userid", "admin");
        ApiPermissions.configureRoles(props);

        assertEquals(2, ApiPermissions.getRoles().size(), "only the role properties define roles");
        assertEquals(Set.of(ApiPermissions.PARTNER_READ, ApiPermissions.PARTNERSHIP_READ), ApiPermissions.getRoles().get("OpenAS2.Reader"));
        assertEquals(Set.of(ApiPermissions.ALL), ApiPermissions.getRoles().get("Admin"));
    }

    @Test
    public void theRolesACallerCarriesGrantTheUnionOfTheirPermissions() throws Exception {
        Map<String, String> props = new HashMap<String, String>();
        props.put(ApiPermissions.ROLE_PROPERTY_PREFIX + "Reader", "partnership:read");
        props.put(ApiPermissions.ROLE_PROPERTY_PREFIX + "CertAdmin", "cert:read,cert:write");
        ApiPermissions.configureRoles(props);

        assertEquals(Set.of(ApiPermissions.PARTNERSHIP_READ, ApiPermissions.CERT_READ, ApiPermissions.CERT_WRITE),
                ApiPermissions.forRoles(Arrays.asList("Reader", "CertAdmin", "SomeOtherApplication.Role")));
        assertTrue(ApiPermissions.forRoles(Arrays.asList("reader")).isEmpty(), "role names are matched exactly");
        assertTrue(ApiPermissions.forRoles(null).isEmpty());
    }

    @Test
    public void aRoleGrantingAnUnknownPermissionStopsTheServerStarting() {
        Map<String, String> props = new HashMap<String, String>();
        props.put(ApiPermissions.ROLE_PROPERTY_PREFIX + "Operator", "partnership:read,partnerships:write");
        OpenAS2Exception e = assertThrows(OpenAS2Exception.class, () -> ApiPermissions.configureRoles(props));
        assertTrue(e.getMessage().contains("Operator") && e.getMessage().contains("partnerships:write"),
                "the error must name the role and the permission: " + e.getMessage());
    }

    @Test
    public void aRolePropertyWithoutARoleNameIsRefused() {
        Map<String, String> props = new HashMap<String, String>();
        props.put(ApiPermissions.ROLE_PROPERTY_PREFIX, "partnership:read");
        assertThrows(OpenAS2Exception.class, () -> ApiPermissions.configureRoles(props));
    }

    @Test
    public void onlyACallerHoldingEveryPermissionIsAnAdministrator() {
        ApiSecurityContext reader = new ApiSecurityContext(
                new ApiPrincipal("reader", "test", Set.of(ApiPermissions.PARTNERSHIP_READ)), true, "Test");
        assertTrue(reader.isUserInRole(ApiSecurityContext.API_USER_ROLE));
        assertFalse(reader.isUserInRole(ApiSecurityContext.ADMIN_ROLE));
        assertFalse(((ApiPrincipal) reader.getUserPrincipal()).hasPermission(ApiPermissions.PARTNERSHIP_WRITE));

        ApiSecurityContext admin = new ApiSecurityContext(
                new ApiPrincipal("admin", ApiPrincipal.AUTH_BASIC, Set.of(ApiPermissions.ALL)), true, "BASIC");
        assertTrue(admin.isUserInRole(ApiSecurityContext.ADMIN_ROLE));
        assertTrue(((ApiPrincipal) admin.getUserPrincipal()).hasPermission(ApiPermissions.ALL),
                "an administrator may run commands without a permission of their own");
    }
}
