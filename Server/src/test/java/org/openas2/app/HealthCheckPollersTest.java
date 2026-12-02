package org.openas2.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openas2.TestUtils;
import org.openas2.XMLSession;
import org.openas2.processor.ProcessorModule;
import org.openas2.processor.receiver.DirectoryPollingModule;
import org.openas2.util.Properties;

/**
 * Verifies that the health check reports directory pollers that are not running.
 * <p>
 * The pollers are not processor modules, so the health check, which checks the active processor
 * modules, never looked at them. A server whose pollers had stopped carried on passing it while
 * sending nothing, so a probe using it could not restart the server.
 */
public class HealthCheckPollersTest {

    private static final Path SRC_CONFIG_DIR = Paths.get("src", "test", "resources", "config").toAbsolutePath();

    private File configDir;
    private XMLSession session;
    private ProcessorModule module;

    @BeforeEach
    public void setUp() throws Exception {
        configDir = Files.createTempDirectory("healthcheck-pollers").toFile();
        for (String f : SRC_CONFIG_DIR.toFile().list()) {
            Files.copy(SRC_CONFIG_DIR.resolve(f), configDir.toPath().resolve(f), StandardCopyOption.REPLACE_EXISTING);
        }
        // The outboxes go in a folder of this test's own rather than the data folder shared by every test
        File propsFile = new File(configDir, "test.openas2.properties");
        Files.write(propsFile.toPath(), ("storageBaseDir=" + new File(configDir, "data").getAbsolutePath().replace('\\', '/') + "\n").getBytes());
        System.setProperty(Properties.OPENAS2_PROPERTIES_FILE_PROP, propsFile.getAbsolutePath());
        session = new XMLSession(configDir.getAbsolutePath() + File.separator + "config.xml");
        // What Session.start() does for the pollers, without opening the ports of the rest of the server
        session.startPartnershipPollers();
        // The health check module the check is run for
        module = mock(ProcessorModule.class);
        when(module.getSession()).thenReturn(session);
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
    public void runningPollersPassTheHealthCheck() {
        assertEquals(new ArrayList<String>(), pollerFailures(), "every poller is running");
    }

    @Test
    public void aStoppedPollerFailsTheHealthCheck() throws Exception {
        DirectoryPollingModule poller = session.getPartnershipPoller("MyCompany-to-PartnerA");
        assertNotNull(poller, "the test partnership declares a poller");
        poller.stop();

        List<String> failures = pollerFailures();

        assertEquals(1, failures.size(), "only the stopped poller should be reported: " + failures);
        assertTrue(failures.get(0).contains("MyCompany-to-PartnerA"), "the failure should name the partnership: " + failures);
    }

    /* ------------------------------------------------------------------------------------- fixtures */

    /** The health check's failures about pollers, leaving out the modules of the server not started here. */
    private List<String> pollerFailures() {
        List<String> pollerFailures = new ArrayList<String>();
        for (String failure : new HealthCheck().runCheck(module)) {
            if (failure.contains("directory poller")) {
                pollerFailures.add(failure);
            }
        }
        return pollerFailures;
    }
}
