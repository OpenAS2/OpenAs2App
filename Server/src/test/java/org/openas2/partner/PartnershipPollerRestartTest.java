package org.openas2.partner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openas2.OpenAS2Exception;
import org.openas2.Session;
import org.openas2.TestUtils;
import org.openas2.XMLSession;
import org.openas2.app.partner.AddPartnershipCommand;
import org.openas2.message.AS2Message;
import org.openas2.message.Message;
import org.openas2.processor.receiver.DirectoryPollingModule;
import org.openas2.util.Properties;

/**
 * Verifies that changing the partnerships through the API leaves the directory pollers sending.
 * <p>
 * An update made through the API reloads the partnerships, which replaces every partnership poller
 * with a new one, and the new ones were never started. Only the reload that followed when the
 * partnerships file was seen to have changed started them, so every change stopped outbound sending
 * for up to the file check interval, and when that reload failed nothing was sent until the server
 * was restarted. Starting the pollers again must also leave the ones already running alone: starting
 * a poller twice gives it a second timer that stopping it never cancels.
 */
public class PartnershipPollerRestartTest {

    private static final Path SRC_CONFIG_DIR = Paths.get("src", "test", "resources", "config").toAbsolutePath();

    private File configDir;
    private XMLSession session;

    @BeforeEach
    public void setUp() throws Exception {
        configDir = Files.createTempDirectory("partnership-poller-restart").toFile();
        for (String f : SRC_CONFIG_DIR.toFile().list()) {
            Files.copy(SRC_CONFIG_DIR.resolve(f), configDir.toPath().resolve(f), StandardCopyOption.REPLACE_EXISTING);
        }
        // The outboxes go in a folder of this test's own rather than the data folder shared by every test
        File propsFile = new File(configDir, "test.openas2.properties");
        Files.write(propsFile.toPath(), ("storageBaseDir=" + new File(configDir, "data").getAbsolutePath().replace('\\', '/') + "\n").getBytes());
        System.setProperty(Properties.OPENAS2_PROPERTIES_FILE_PROP, propsFile.getAbsolutePath());
        session = new XMLSession(configDir.getAbsolutePath() + File.separator + "config.xml");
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
    public void pollersAreNotStartedWhileTheServerIsLoading() {
        // Session.start() starts them once everything is wired up, so loading must not start them early
        assertFalse(pollers().isEmpty(), "the test partnerships declare pollers");
        for (DirectoryPollingModule poller : pollers()) {
            assertFalse(poller.isRunning(), "a poller must not start before the server does");
        }
    }

    @Test
    public void updatingAPartnerThroughTheApiLeavesThePollersRunning() throws Exception {
        serverStarted();
        int pollerCount = pollers().size();

        Map<String, String> attributes = new HashMap<String, String>();
        attributes.put("email", "as2@partnera.example");
        factory().updatePartner("PartnerA", attributes);

        assertEquals(pollerCount, pollers().size());
        assertAllRunning("updating a partner must not stop the pollers sending");
    }

    @Test
    public void updatingAPartnershipThroughTheApiLeavesThePollersRunning() throws Exception {
        serverStarted();

        Map<String, String> attributes = new HashMap<String, String>();
        attributes.put("subject", "Updated subject");
        factory().updatePartnership("MyCompany-to-PartnerA", attributes, null, null, null);

        assertAllRunning("updating a partnership must not stop the pollers sending");
    }

    @Test
    public void aPartnershipAddedThroughTheApiStartsPolling() throws Exception {
        serverStarted();

        String outbox = new File(configDir, "outbox-added").getAbsolutePath().replace('\\', '/');
        new AddPartnershipCommand().execute(factory(), new Object[] {"PartnerA-to-PartnerB", "PartnerA", "PartnerB",
            "pollerConfig.enabled=true", "pollerConfig.outboxdir=" + outbox});

        DirectoryPollingModule added = session.getPartnershipPoller("PartnerA-to-PartnerB");
        assertNotNull(added, "the added partnership declares a poller");
        assertTrue(added.isRunning(), "a partnership added through the API must start sending straight away");
        assertAllRunning("adding a partnership must not stop the other pollers");
    }

    @Test
    public void startingThePollersAgainLeavesARunningPollerAlone() throws Exception {
        CountingPoller poller = CountingPoller.register(session, new File(configDir, "outbox-counting"), false);
        serverStarted();
        assertEquals(1, poller.timerThreads(), "the poller should have one timer once started");

        // What a reload does, while the pollers declared in config.xml are still running
        session.startPartnershipPollers();

        assertEquals(1, poller.timerThreads(), "starting a running poller again must not give it a second timer");
        poller.stop();
        assertTrue(poller.awaitNoTimerThreads(5000), "stopping a poller must leave nothing polling");
    }

    @Test
    public void aPollerThatFailsToStartDoesNotStopTheOthersStarting() throws Exception {
        CountingPoller.register(session, new File(configDir, "outbox-failing"), true);
        // Started first, so the others are only started if a failure does not end the loop
        Map<String, Map<String, Object>> failingFirst = new LinkedHashMap<String, Map<String, Object>>();
        for (Map.Entry<String, Map<String, Object>> entry : session.getPolledDirectories().entrySet()) {
            if (entry.getValue().get("pollerInstance") instanceof CountingPoller) {
                failingFirst.put(entry.getKey(), entry.getValue());
            }
        }
        failingFirst.putAll(session.getPolledDirectories());
        session.setPolledDirectories(failingFirst);

        assertThrows(OpenAS2Exception.class, this::serverStarted, "the failure must still be reported");

        for (DirectoryPollingModule poller : pollers()) {
            if (!(poller instanceof CountingPoller)) {
                assertTrue(poller.isRunning(), "one poller failing to start must not leave the others stopped");
            }
        }
    }

    /* ------------------------------------------------------------------------------------- fixtures */

    /** What Session.start() does for the pollers, without opening the ports of the rest of the server. */
    private void serverStarted() throws Exception {
        session.startPartnershipPollers();
    }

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

    private void assertAllRunning(String message) {
        assertFalse(pollers().isEmpty(), "the test partnerships declare pollers");
        for (Map.Entry<String, Map<String, Object>> entry : session.getPolledDirectories().entrySet()) {
            DirectoryPollingModule poller = (DirectoryPollingModule) entry.getValue().get("pollerInstance");
            assertTrue(poller.isRunning(), message + ": " + entry.getValue().get("partnershipName") + " is stopped");
        }
    }

    /** A poller declared as in config.xml, with a timer thread named so a test can count them. */
    private static class CountingPoller extends DirectoryPollingModule {
        private final String name = "CountingPoller-" + System.nanoTime();
        private boolean failToStart;

        static CountingPoller register(XMLSession session, File outbox, boolean failToStart) throws Exception {
            CountingPoller poller = new CountingPoller();
            poller.failToStart = failToStart;
            Map<String, String> options = new HashMap<String, String>();
            options.put(PARAM_OUTBOX_DIRECTORY, outbox.getAbsolutePath());
            options.put(PARAM_ERROR_DIRECTORY, new File(outbox, "error").getAbsolutePath());
            options.put("interval", "1");
            poller.init(session, options);
            Map<String, Object> meta = new HashMap<String, Object>();
            meta.put("partnershipName", "generic");
            meta.put("configSource", Session.CONFIG_POLLER);
            meta.put("pollerInstance", poller);
            session.getPolledDirectories().put(outbox.getAbsolutePath(), meta);
            return poller;
        }

        @Override
        public String getName() {
            return name;
        }

        @Override
        public void doStart() throws OpenAS2Exception {
            if (failToStart) {
                throw new OpenAS2Exception("Simulated failure to start");
            }
            super.doStart();
        }

        @Override
        protected Message createMessage() {
            return new AS2Message();
        }

        int timerThreads() {
            int count = 0;
            for (Thread thread : Thread.getAllStackTraces().keySet()) {
                if (thread.isAlive() && name.equals(thread.getName())) {
                    count++;
                }
            }
            return count;
        }

        boolean awaitNoTimerThreads(long timeoutMillis) throws InterruptedException {
            long deadline = System.currentTimeMillis() + timeoutMillis;
            while (timerThreads() > 0 && System.currentTimeMillis() < deadline) {
                Thread.sleep(50);
            }
            return timerThreads() == 0;
        }
    }
}
