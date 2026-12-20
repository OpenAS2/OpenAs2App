package org.openas2.cmd.processor.restapi;

import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.joran.JoranConfigurator;
import ch.qos.logback.classic.util.LogbackMDCAdapter;
import ch.qos.logback.core.status.Status;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The shipped logback.xml sends the "OpenAS2.audit" lines to a file of their own only when AUDIT_LOG_ENABLED is
 * true, using a logback condition. A condition that logback cannot load is not fatal: it reports an error status
 * and carries on as if the condition were false, so a mistake in it leaves operators who turned the audit file on
 * with no audit file and nothing in the server log saying why. This loads the real configuration with the switch
 * unset, true and false, and checks where an audit line ends up and that logback reported no errors.
 */
public class AuditLogConfigTest {

    private static final File SHIPPED_CONFIG = new File("src/config/logback.xml");
    private static final String AUDIT_LINE = "user=alice auth=basic method=GET result=OK";

    @TempDir
    Path logDir;

    @Test
    public void theAuditLinesGoToTheMainLogWhenTheSwitchIsNotSet() throws Exception {
        List<String> errors = logAuditLine(null);

        assertEquals(List.of(), errors, "the shipped logback.xml must load without errors");
        assertFalse(auditFile().isPresent(), "no audit file must be created unless AUDIT_LOG_ENABLED is true");
        assertTrue(mainLog().contains(AUDIT_LINE), "without the switch the audit line must go to the main log");
    }

    @Test
    public void theAuditLinesGoToTheirOwnFileWhenTheSwitchIsTrue() throws Exception {
        List<String> errors = logAuditLine("true");

        assertEquals(List.of(), errors, "the shipped logback.xml must load without errors");
        assertTrue(auditFile().isPresent(), "AUDIT_LOG_ENABLED=true must create the audit file");
        assertTrue(read(auditFile().get()).contains(AUDIT_LINE), "the audit line must be written to the audit file");
        assertFalse(mainLog().contains(AUDIT_LINE), "the audit line must not also be copied to the main log");
    }

    @Test
    public void theAuditLinesGoToTheMainLogWhenTheSwitchIsFalse() throws Exception {
        List<String> errors = logAuditLine("false");

        assertEquals(List.of(), errors, "the shipped logback.xml must load without errors");
        assertFalse(auditFile().isPresent(), "AUDIT_LOG_ENABLED=false must not create the audit file");
        assertTrue(mainLog().contains(AUDIT_LINE), "with the switch off the audit line must go to the main log");
    }

    /**
     * Configures a private logger context from the shipped file, logs one audit line and stops the context so the
     * files are closed (Windows cannot delete the temporary folder while they are open).
     *
     * @param auditLogEnabled - the AUDIT_LOG_ENABLED value, or null to leave it unset
     * @return the error statuses logback reported while loading the configuration
     */
    private List<String> logAuditLine(String auditLogEnabled) throws Exception {
        LoggerContext context = new LoggerContext();
        context.setMDCAdapter(new LogbackMDCAdapter());
        context.putProperty("OPENAS2_LOG_DIR", logDir.toString());
        if (auditLogEnabled != null) {
            context.putProperty("AUDIT_LOG_ENABLED", auditLogEnabled);
        }
        try {
            JoranConfigurator configurator = new JoranConfigurator();
            configurator.setContext(context);
            configurator.doConfigure(SHIPPED_CONFIG);
            context.getLogger("OpenAS2.audit").info(AUDIT_LINE);
        } finally {
            context.stop();
        }
        return context.getStatusManager().getCopyOfStatusList().stream()
                .filter(s -> s.getLevel() == Status.ERROR)
                .map(Status::getMessage)
                .collect(Collectors.toList());
    }

    private Optional<Path> auditFile() throws IOException {
        try (Stream<Path> files = Files.list(logDir)) {
            return files.filter(f -> f.getFileName().toString().startsWith("audit-")).findFirst();
        }
    }

    private String mainLog() throws IOException {
        try (Stream<Path> files = Files.list(logDir)) {
            Path log = files.filter(f -> f.getFileName().toString().startsWith("log-")).findFirst()
                    .orElseThrow(() -> new AssertionError("the main log file must be created"));
            return read(log);
        }
    }

    private static String read(Path file) throws IOException {
        return new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
    }
}
