package org.openas2.processor.msgtracking;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestInstance.Lifecycle;
import org.openas2.app.BaseServerSetup;
import org.openas2.message.AS2Message;
import org.openas2.message.Message;
import org.openas2.processor.ProcessorModule;

import java.nio.file.Files;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * An asynchronous MDN can be received and processed before the thread that sent the message records
 * that it is now waiting for one: the partner answers quickly, or before it returns the HTTP response
 * to the POST. The sending thread's late "await async MDN" state must not overwrite the outcome the
 * MDN already recorded, or a delivered message is shown as still waiting for its MDN forever.
 */
@TestInstance(Lifecycle.PER_CLASS)
public class DbTrackingModuleLateAwaitStateTest extends BaseServerSetup {

    private DbTrackingModule db;

    @BeforeAll
    public void setUp() throws Exception {
        super.createFileSystemResources(this.getClass().getName());
        super.setStartActiveModules(true);
        super.setup();

        List<ProcessorModule> mpl = session.getProcessor().getModulesSupportingAction(TrackingModule.DO_TRACK_MSG);
        db = (DbTrackingModule) mpl.get(0);

        try (Connection conn = db.dbHandler.getConnection()) {
            Statement s = conn.createStatement();
            String ddl = new String(Files.readAllBytes(Paths.get("src", "config", "db_ddl.sql")));
            for (String statement : ddl.split(";")) {
                if (!statement.trim().isEmpty()) {
                    s.execute(statement);
                }
            }
        }
    }

    private void track(String msgId, String state, String status) {
        Map<String, String> map = new HashMap<String, String>();
        map.put(DbTrackingModule.FIELDS.MSG_ID, msgId);
        map.put(DbTrackingModule.FIELDS.SENDER_ID, "SENDER");
        map.put(DbTrackingModule.FIELDS.RECEIVER_ID, "RECEIVER");
        map.put(DbTrackingModule.FIELDS.STATE, state);
        map.put(DbTrackingModule.FIELDS.STATE_MSG, Message.STATE_MSGS.get(state));
        map.put(DbTrackingModule.FIELDS.STATUS, status);
        db.persist(new AS2Message(), map);
    }

    private String[] read(String msgId) throws Exception {
        try (Connection conn = db.dbHandler.getConnection();
             PreparedStatement ps = conn.prepareStatement("SELECT STATE, STATE_MSG, STATUS FROM msg_metadata WHERE MSG_ID = ?")) {
            ps.setString(1, msgId);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next(), "the tracking record should exist");
                return new String[] {rs.getString(1), rs.getString(2), rs.getString(3)};
            }
        }
    }

    @Test
    public void lateAwaitStateDoesNotOverwriteASuccessfulMdn() throws Exception {
        track("<late-ok@openas2>", Message.MSG_STATE_SEND_START, Message.MSG_STATUS_MSG_SEND);
        track("<late-ok@openas2>", Message.MSG_STATE_MSG_SENT_MDN_RECEIVED_OK, Message.MSG_STATUS_MSG_CLEANUP);
        track("<late-ok@openas2>", Message.MSG_STATE_MSG_SENT_AWAIT_ASYNC_MDN_RESPONSE, Message.MSG_STATUS_MDN_WAIT);

        String[] row = read("<late-ok@openas2>");
        assertEquals(Message.MSG_STATE_MSG_SENT_MDN_RECEIVED_OK, row[0]);
        assertEquals(Message.STATE_MSGS.get(Message.MSG_STATE_MSG_SENT_MDN_RECEIVED_OK), row[1]);
        assertEquals(Message.MSG_STATUS_MSG_CLEANUP, row[2]);
    }

    @Test
    public void lateAwaitStateDoesNotOverwriteAnMdnError() throws Exception {
        track("<late-error@openas2>", Message.MSG_STATE_MSG_SENT_MDN_RECEIVED_ERROR, Message.MSG_STATUS_MDN_PROCESS_INIT);
        track("<late-error@openas2>", Message.MSG_STATE_MSG_SENT_AWAIT_ASYNC_MDN_RESPONSE, Message.MSG_STATUS_MDN_WAIT);

        assertEquals(Message.MSG_STATE_MSG_SENT_MDN_RECEIVED_ERROR, read("<late-error@openas2>")[0]);
    }

    @Test
    public void lateAwaitStateDoesNotOverwriteAMicMismatch() throws Exception {
        track("<late-mic@openas2>", Message.MSG_STATE_MIC_MISMATCH, Message.MSG_STATUS_MDN_PROCESS_INIT);
        track("<late-mic@openas2>", Message.MSG_STATE_MSG_SENT_AWAIT_ASYNC_MDN_RESPONSE, Message.MSG_STATUS_MDN_WAIT);

        assertEquals(Message.MSG_STATE_MIC_MISMATCH, read("<late-mic@openas2>")[0]);
    }

    @Test
    public void awaitStateIsStillRecordedAfterSending() throws Exception {
        track("<in-order@openas2>", Message.MSG_STATE_SEND_START, Message.MSG_STATUS_MSG_SEND);
        track("<in-order@openas2>", Message.MSG_STATE_MSG_SENT_AWAIT_ASYNC_MDN_RESPONSE, Message.MSG_STATUS_MDN_WAIT);

        assertEquals(Message.MSG_STATE_MSG_SENT_AWAIT_ASYNC_MDN_RESPONSE, read("<in-order@openas2>")[0]);
    }

    @Test
    public void mdnReceivedAfterAwaitingStillReplacesTheAwaitState() throws Exception {
        track("<await-then-ok@openas2>", Message.MSG_STATE_MSG_SENT_AWAIT_ASYNC_MDN_RESPONSE, Message.MSG_STATUS_MDN_WAIT);
        track("<await-then-ok@openas2>", Message.MSG_STATE_MSG_SENT_MDN_RECEIVED_OK, Message.MSG_STATUS_MSG_CLEANUP);

        assertEquals(Message.MSG_STATE_MSG_SENT_MDN_RECEIVED_OK, read("<await-then-ok@openas2>")[0]);
    }
}
