package org.openas2.processor.receiver;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestInstance.Lifecycle;
import org.openas2.app.BaseServerSetup;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * An orderly stop closes each HTTP listener's socket to end its accept() loop. That closed socket
 * used to be logged as ERROR "Failed transferring data over HTTP connection: Socket closed", once
 * per listener (issue #661), which monitoring that alerts on ERROR lines had to filter out by text.
 */
@TestInstance(Lifecycle.PER_CLASS)
public class NetModuleShutdownLoggingTest extends BaseServerSetup {

    @BeforeAll
    public void setUp() throws Exception {
        super.createFileSystemResources(this.getClass().getName());
        super.setStartActiveModules(true);
        super.setup();
    }

    @AfterAll
    public void tearDown() throws Exception {
        super.tearDown();
    }

    private static boolean listenersRunning() {
        return Thread.getAllStackTraces().keySet().stream()
                .anyMatch(t -> t.isAlive() && t.getName().startsWith("HTTPServerThread"));
    }

    @Test
    public void anOrderlyStopLogsNoErrorForTheClosedListeners() throws Exception {
        assertTrue(listenersRunning(), "the test configuration should start at least one HTTP listener");

        Logger netLogger = (Logger) LoggerFactory.getLogger(NetModule.class);
        ListAppender<ILoggingEvent> captured = new ListAppender<ILoggingEvent>();
        captured.start();
        netLogger.addAppender(captured);
        try {
            session.stop();
            long deadline = System.currentTimeMillis() + 10000;
            while (listenersRunning() && System.currentTimeMillis() < deadline) {
                Thread.sleep(50);
            }
        } finally {
            netLogger.detachAppender(captured);
        }

        assertTrue(!listenersRunning(), "the HTTP listener threads should end after the stop");
        List<String> errors = captured.list.stream()
                .filter(e -> e.getLevel().isGreaterOrEqual(Level.ERROR))
                .map(ILoggingEvent::getFormattedMessage)
                .collect(Collectors.toList());
        assertTrue(errors.isEmpty(), "an orderly stop should not log errors: " + errors);

        // leave the session running for the shared tear down
        session.start();
    }
}
