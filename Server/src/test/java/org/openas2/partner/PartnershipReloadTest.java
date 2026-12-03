package org.openas2.partner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openas2.OpenAS2Exception;
import org.openas2.TestUtils;
import org.openas2.XMLSession;
import org.openas2.processor.receiver.DirectoryPollingModule;
import org.openas2.util.Properties;
import org.w3c.dom.Document;

/**
 * Verifies that reloading the partnerships file cannot interfere with the partner and partnership
 * commands, and that a reload that fails leaves the running configuration as it was.
 * <p>
 * The reload that follows a change to the file used to read the document without the lock the
 * commands hold. The document is not safe to use from two threads at once, even when both only
 * read it, so while the API was in use a reload could fail on a partnership that was correct in the
 * file, reporting it as missing its sender or receiver. The reload also replaced the document the
 * commands work on before checking it loaded, so after a failed reload every change made through
 * the API failed with the same error until the server was restarted.
 */
public class PartnershipReloadTest {

    private static final Path SRC_CONFIG_DIR = Paths.get("src", "test", "resources", "config").toAbsolutePath();

    private File configDir;
    private File partnershipsFile;
    private XMLSession session;

    @BeforeEach
    public void setUp() throws Exception {
        configDir = Files.createTempDirectory("partnership-reload").toFile();
        for (String f : SRC_CONFIG_DIR.toFile().list()) {
            Files.copy(SRC_CONFIG_DIR.resolve(f), configDir.toPath().resolve(f), StandardCopyOption.REPLACE_EXISTING);
        }
        partnershipsFile = new File(configDir, "partnerships.xml");
        // The outboxes go in a folder of this test's own rather than the data folder shared by every test
        File propsFile = new File(configDir, "test.openas2.properties");
        Files.write(propsFile.toPath(), ("storageBaseDir=" + new File(configDir, "data").getAbsolutePath().replace('\\', '/') + "\n").getBytes());
        System.setProperty(Properties.OPENAS2_PROPERTIES_FILE_PROP, propsFile.getAbsolutePath());
        session = new XMLSession(configDir.getAbsolutePath() + File.separator + "config.xml");
        // What Session.start() does for the pollers, without opening the ports of the rest of the server
        session.startPartnershipPollers();
    }

    @AfterEach
    public void tearDown() throws Exception {
        try {
            session.stop();
        } finally {
            System.clearProperty(Properties.OPENAS2_PROPERTIES_FILE_PROP);
            TestUtils.deleteDirectory(configDir);
        }
    }

    @Test
    public void aFailedReloadLeavesTheRunningConfigurationInPlace() throws Exception {
        XMLPartnershipFactory factory = factory();
        Document running = factory.getPartnershipsXml();
        List<Partnership> partnerships = factory.getPartnerships();
        List<DirectoryPollingModule> pollers = pollers();
        removeFromFile("<receiver name=\"PartnerA\"/>");

        assertThrows(OpenAS2Exception.class, factory::refresh, "a partnership with no receiver cannot be loaded");

        assertSame(running, factory.getPartnershipsXml(), "the commands must keep working on the document that loaded");
        assertSame(partnerships, factory.getPartnerships(), "the running partnerships must be left in place");
        assertEquals(pollers, pollers(), "the running pollers must be left in place");
        for (DirectoryPollingModule poller : pollers) {
            assertTrue(poller.isRunning(), "a failed reload must not stop a poller");
        }
    }

    @Test
    public void aChangeMadeThroughTheApiStillWorksAfterAFailedReload() throws Exception {
        removeFromFile("<receiver name=\"PartnerA\"/>");
        assertThrows(OpenAS2Exception.class, factory()::refresh);

        Map<String, String> attributes = new HashMap<String, String>();
        attributes.put("email", "as2@partnerb.example");
        // This used to fail on the partnership the failed reload had left in the document
        factory().updatePartner("PartnerB", attributes);
    }

    @Test
    public void aReloadWaitsForTheCommandInProgress() throws Exception {
        XMLPartnershipFactory factory = factory();
        Document running = factory.getPartnershipsXml();
        List<DirectoryPollingModule> pollers = pollers();
        AtomicReference<Throwable> failure = new AtomicReference<Throwable>();
        Thread reload = new Thread(() -> {
            try {
                factory.refresh();
            } catch (Throwable e) {
                failure.set(e);
            }
        });

        // Commands hold the factory's lock while they read or change the document
        synchronized (factory) {
            reload.start();
            reload.join(1000);
            assertTrue(reload.isAlive(), "the reload must wait for the command holding the lock");
            assertSame(running, factory.getPartnershipsXml(), "the document must not be replaced under a command");
            assertEquals(pollers, pollers(), "the pollers must not be replaced under a command");
        }

        reload.join(15000);
        assertFalse(reload.isAlive(), "the reload should run once the command has finished");
        if (failure.get() != null) {
            throw new AssertionError("the reload failed", failure.get());
        }
        assertNotSame(running, factory.getPartnershipsXml(), "the reload should then replace the document");
    }

    /* ------------------------------------------------------------------------------------- fixtures */

    private XMLPartnershipFactory factory() throws Exception {
        return (XMLPartnershipFactory) session.getPartnershipFactory();
    }

    private List<DirectoryPollingModule> pollers() {
        List<DirectoryPollingModule> pollers = new ArrayList<DirectoryPollingModule>();
        for (Map<String, Object> meta : session.getPolledDirectories().values()) {
            pollers.add((DirectoryPollingModule) meta.get("pollerInstance"));
        }
        return pollers;
    }

    private void removeFromFile(String text) throws Exception {
        String content = new String(Files.readAllBytes(partnershipsFile.toPath()), StandardCharsets.UTF_8);
        assertTrue(content.contains(text), "the test partnerships file no longer contains " + text);
        Files.write(partnershipsFile.toPath(), content.replace(text, "").getBytes(StandardCharsets.UTF_8));
    }
}
