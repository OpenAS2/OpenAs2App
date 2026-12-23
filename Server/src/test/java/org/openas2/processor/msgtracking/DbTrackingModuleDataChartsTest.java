package org.openas2.processor.msgtracking;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestInstance.Lifecycle;
import org.openas2.app.BaseServerSetup;
import org.openas2.cmd.CommandResult;
import org.openas2.app.message.GetDataForCharts;
import org.openas2.message.MessageFactory;
import org.openas2.processor.ProcessorModule;

/**
 * Verifies that the chart data query only ever treats its dates as dates.
 * <p>
 * The start and end dates come from the caller (the REST API hands its query parameters to the command) and were
 * placed in the SQL text, so a crafted value could change the query and run statements of its own against the
 * tracking database, which runs as its administrator. They are now parsed as days and bound as parameters, and a
 * value that is not a day is refused.
 */
@TestInstance(Lifecycle.PER_CLASS)
public class DbTrackingModuleDataChartsTest extends BaseServerSetup {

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
            s.executeUpdate(insertSql("chart-before", "2020-01-01 10:00:00"));
            s.executeUpdate(insertSql("chart-first-day", "2026-06-15 00:00:00"));
            s.executeUpdate(insertSql("chart-last-day", "2026-06-20 23:59:00"));
            s.executeUpdate(insertSql("chart-after", "2030-01-01 00:00:00"));
        }
    }

    private String insertSql(String msgId, String createDt) {
        return "INSERT INTO msg_metadata (msg_id, sender_id, receiver_id, state, create_dt) VALUES ('"
                + msgId + "', 'SENDER', 'RECEIVER', 'MSG_STATUS_MSG_SENT', '" + createDt + "')";
    }

    @AfterAll
    public void tearDown() throws Exception {
        super.tearDown();
    }

    @Test
    public void returnsTheMessagesCreatedFromTheStartOfTheFirstDayToTheEndOfTheLast() {
        List<String> ids = ids(db.getDataCharts(dates("2026-06-15", "2026-06-20")));
        assertEquals(2, ids.size(), "only the messages within the two days, inclusive, belong in the chart: " + ids);
        assertTrue(ids.contains("chart-first-day") && ids.contains("chart-last-day"), ids.toString());
    }

    @Test
    public void aDateCarryingSqlIsRefusedRatherThanRun() {
        HashMap<String, String> crafted = dates("2000-01-01 00:00:00' as TIMESTAMP) OR 1=1 OR CREATE_DT < CAST('2000-01-01", "2000-01-02");
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> db.getDataCharts(crafted));
        assertTrue(e.getMessage().contains("startDate"), "the error should name the bad parameter: " + e.getMessage());

        HashMap<String, String> craftedEnd = dates("2000-01-01", "2030-12-31' as TIMESTAMP) OR ('1'='1");
        assertThrows(IllegalArgumentException.class, () -> db.getDataCharts(craftedEnd));
    }

    @Test
    public void aMissingDateIsRefused() {
        HashMap<String, String> onlyStart = new HashMap<String, String>();
        onlyStart.put("startDate", "2026-06-15");
        assertThrows(IllegalArgumentException.class, () -> db.getDataCharts(onlyStart));
    }

    @Test
    public void theCommandAnswersABadDateWithAnError() throws Exception {
        GetDataForCharts command = new GetDataForCharts();
        command.init(session, new HashMap<String, String>());
        CommandResult result = command.execute(org.mockito.Mockito.mock(MessageFactory.class),
                new Object[] {"startDate=yesterday' OR '1'='1", "endDate=2026-06-20"});
        assertEquals(CommandResult.TYPE_ERROR, result.getType(), "a bad date must be reported, not run or thrown: " + result.getResults());
    }

    private static HashMap<String, String> dates(String start, String end) {
        HashMap<String, String> map = new HashMap<String, String>();
        map.put("startDate", start);
        map.put("endDate", end);
        return map;
    }

    private static List<String> ids(ArrayList<HashMap<String, String>> rows) {
        List<String> ids = new ArrayList<String>();
        for (HashMap<String, String> row : rows) {
            ids.add(row.get("MSG_ID"));
        }
        return ids;
    }
}
