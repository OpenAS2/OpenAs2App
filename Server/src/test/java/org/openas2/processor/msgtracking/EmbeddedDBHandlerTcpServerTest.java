package org.openas2.processor.msgtracking;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.ServerSocket;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The H2 TCP server exposes the tracking database, with its administrator account, beyond the OpenAS2 process.
 * It must only start when asked for, and only accept other hosts when that is asked for too.
 */
public class EmbeddedDBHandlerTcpServerTest {

    @TempDir
    Path dbDir;

    private Map<String, String> params(String start, String allowOthers) throws Exception {
        Map<String, String> params = new HashMap<String, String>();
        params.put(DbTrackingModule.PARAM_DB_DIRECTORY, dbDir.toString());
        if (start != null) {
            params.put(DbTrackingModule.PARAM_TCP_SERVER_START, start);
            try (ServerSocket free = new ServerSocket(0)) {
                params.put(DbTrackingModule.PARAM_TCP_SERVER_PORT, String.valueOf(free.getLocalPort()));
            }
        }
        if (allowOthers != null) {
            params.put(DbTrackingModule.PARAM_TCP_SERVER_ALLOW_OTHERS, allowOthers);
        }
        return params;
    }

    private EmbeddedDBHandler start(Map<String, String> params) throws Exception {
        EmbeddedDBHandler handler = new EmbeddedDBHandler();
        handler.start("jdbc:h2:" + dbDir.resolve("openas2").toString(), "sa", "test-only", params);
        return handler;
    }

    @Test
    public void tcpServerDoesNotStartUnlessAskedFor() throws Exception {
        EmbeddedDBHandler handler = start(params(null, null));
        try {
            assertNull(handler.getTcpServer(), "without tcp_server_start the TCP server must not start");
        } finally {
            handler.stop();
        }
    }

    @Test
    public void tcpServerOnlyAcceptsLocalConnectionsByDefault() throws Exception {
        EmbeddedDBHandler handler = start(params("true", null));
        try {
            assertNotNull(handler.getTcpServer());
            assertFalse(handler.getTcpServer().getService().getAllowOthers(),
                    "other hosts must only be accepted with tcp_server_allow_others=true");
        } finally {
            handler.stop();
        }
    }

    @Test
    public void tcpServerAcceptsOtherHostsOnlyWhenConfigured() throws Exception {
        EmbeddedDBHandler handler = start(params("true", "true"));
        try {
            assertTrue(handler.getTcpServer().getService().getAllowOthers());
        } finally {
            handler.stop();
        }
    }
}