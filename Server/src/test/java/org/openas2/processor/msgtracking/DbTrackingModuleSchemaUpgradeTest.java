package org.openas2.processor.msgtracking;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestInstance.Lifecycle;
import org.openas2.app.BaseServerSetup;
import org.openas2.message.AS2Message;
import org.openas2.processor.ProcessorModule;

import java.nio.file.Files;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A tracking table created by an older version (including the prebuilt database in the distribution) has no
 * MDN_FILE_PATH column; DbTrackingModule must add it on start so MDN lookups and downloads work.
 */
@TestInstance(Lifecycle.PER_CLASS)
public class DbTrackingModuleSchemaUpgradeTest extends BaseServerSetup {

    private DbTrackingModule db;

    @BeforeAll
    public void setUp() throws Exception {
        super.createFileSystemResources(this.getClass().getName());
        super.setStartActiveModules(true);
        super.setup();

        List<ProcessorModule> mpl = session.getProcessor().getModulesSupportingAction(TrackingModule.DO_TRACK_MSG);
        db = (DbTrackingModule) mpl.get(0);

        try (Connection conn = db.dbHandler.getConnection(); Statement s = conn.createStatement()) {
            String ddl = new String(Files.readAllBytes(Paths.get("src", "config", "db_ddl.sql")));
            for (String statement : ddl.split(";")) {
                if (!statement.trim().isEmpty()) {
                    s.execute(statement);
                }
            }
        }
    }

    private boolean hasMdnFilePathColumn() throws Exception {
        try (Connection conn = db.dbHandler.getConnection();
             ResultSet rs = conn.getMetaData().getColumns(null, null, "MSG_METADATA", "MDN_FILE_PATH")) {
            return rs.next();
        }
    }

    @Test
    public void missingMdnFilePathColumnIsAddedAndUsable() throws Exception {
        // What an older database looks like
        try (Connection conn = db.dbHandler.getConnection(); Statement s = conn.createStatement()) {
            s.execute("ALTER TABLE msg_metadata DROP COLUMN IF EXISTS mdn_file_path");
        }
        assertFalse(hasMdnFilePathColumn());

        db.upgradeSchema();
        assertTrue(hasMdnFilePathColumn(), "the missing column must be added");

        // Running it again on an up to date table changes nothing and does not fail
        db.upgradeSchema();
        assertTrue(hasMdnFilePathColumn());

        Map<String, String> map = new HashMap<String, String>();
        map.put(DbTrackingModule.FIELDS.MSG_ID, "<upgrade@openas2>");
        map.put(DbTrackingModule.FIELDS.SENDER_ID, "SENDER");
        map.put(DbTrackingModule.FIELDS.RECEIVER_ID, "RECEIVER");
        map.put(DbTrackingModule.FIELDS.MDN_FILE_PATH, "/data/mdn/upgrade.mdn");
        db.persist(new AS2Message(), map);
        assertEquals("/data/mdn/upgrade.mdn", db.getMdnFilePathByMessageId("<upgrade@openas2>"),
                "an MDN path stored after the upgrade must be found by message ID");
    }
}
