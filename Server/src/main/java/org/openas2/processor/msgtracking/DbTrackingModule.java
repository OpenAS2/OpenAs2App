/* Copyright Uhuru Technology 2016 https://www.uhurutechnology.com
 * Distributed under the GPLv3 license or a commercial license must be acquired.
 */
package org.openas2.processor.msgtracking;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.openas2.OpenAS2Exception;
import org.openas2.Session;
import org.openas2.message.Message;
import org.openas2.params.ComponentParameters;
import org.openas2.params.CompositeParameters;
import org.openas2.params.ParameterParser;
import org.openas2.util.DateUtil;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public class DbTrackingModule extends BaseMsgTrackingModule {
    public static final String PARAM_TCP_SERVER_START = "tcp_server_start";
    public static final String PARAM_TCP_SERVER_PORT = "tcp_server_port";
    public static final String PARAM_TCP_SERVER_PWD = "tcp_server_password";
    /** Lets the H2 TCP server accept connections from other hosts (it only accepts local ones otherwise). */
    public static final String PARAM_TCP_SERVER_ALLOW_OTHERS = "tcp_server_allow_others";
    public static final String PARAM_DB_USER = "db_user";
    public static final String PARAM_DB_PWD = "db_pwd";
    public static final String PARAM_DB_NAME = "db_name";
    public static final String PARAM_TABLE_NAME = "table_name";
    public static final String PARAM_DB_DIRECTORY = "db_directory";
    public static final String PARAM_JDBC_CONNECT_STRING = "jdbc_connect_string";
    public static final String PARAM_JDBC_DRIVER = "jdbc_driver";
    public static final String PARAM_JDBC_SERVER_URL = "jdbc_server_url";
    public static final String PARAM_JDBC_PARAMS = "jdbc_extra_parameters";
    public static final String PARAM_JDBC_POOL_PROPS_FILE = "jdbc_pool_properties_file";
    public static final String PARAM_SQL_ESCAPE_CHARACTER = "sql_escape_character";
    public static final String PARAM_USE_EMBEDDED_DB = "use_embedded_db";
    public static final String PARAM_FORCE_LOAD_JDBC_DRIVER = "force_load_jdbc_driver";

    private String dbUser = null;
    private String dbPwd = null;
    private String jdbcConnectString = null;
    private String configBaseDir = null;
    private String jdbcDriver = null;
    private boolean isRunning = false;
    private String sqlEscapeChar = "'";
    private boolean useEmbeddedDB = true;
    private boolean forceLoadJdbcDriver = false;
    private String dbPlatform = "h2";
    private String tableName = null;
    IDBHandler dbHandler = null;

    private Logger logger = LoggerFactory.getLogger(DbTrackingModule.class);

    public void init(Session session, Map<String, String> options) throws OpenAS2Exception {
        super.init(session, options);
        CompositeParameters paramParser = createParser();
        dbUser = getParameter(PARAM_DB_USER, true);
        dbPwd = getParameter(PARAM_DB_PWD, true);
        configBaseDir = session.getBaseDirectory();
        jdbcConnectString = getParameter(PARAM_JDBC_CONNECT_STRING, true);
        // String is immutable - assign the result or the substitution is lost
        jdbcConnectString = jdbcConnectString.replace("%home%", configBaseDir);
        // Support component attributes in connect string
        jdbcConnectString = ParameterParser.parse(jdbcConnectString, paramParser);
        dbPlatform = jdbcConnectString.replaceAll(".*jdbc:([^:]*):.*", "$1");
        jdbcDriver = getParameter(PARAM_JDBC_DRIVER, false);
        sqlEscapeChar = getParameter(PARAM_SQL_ESCAPE_CHARACTER, "'");
        useEmbeddedDB = "true".equals(getParameter(PARAM_USE_EMBEDDED_DB, "true"));
        forceLoadJdbcDriver = "true".equals(getParameter(PARAM_FORCE_LOAD_JDBC_DRIVER, "false"));
        tableName = getParameter(PARAM_TABLE_NAME, "msg_metadata");
        if (!useEmbeddedDB && forceLoadJdbcDriver) {
            try {

                Class.forName(jdbcDriver);

            } catch (ClassNotFoundException e) {

                logger.error("Failed to load JDBC driver: " + jdbcDriver, e);
                e.printStackTrace();
                return;

            }
        }
    }

    protected CompositeParameters createParser() {
        CompositeParameters params = new CompositeParameters(true);

        params.add("component", new ComponentParameters(this));
        return params;
    }

    /**
     * An asynchronous MDN can be received and processed before the thread that sent the message
     * records that it is waiting for one (the partner answers before it returns the HTTP response to
     * the POST, or very soon after). That late "await async MDN" state would overwrite the outcome the
     * MDN already recorded and leave a delivered message shown as waiting for its MDN forever, so the
     * state, its text and the status are left as they are when the MDN outcome is already stored.
     */
    private void keepOutcomeOfAnEarlierMdn(ResultSet existing, Map<String, String> map) throws SQLException {
        if (!Message.MSG_STATE_MSG_SENT_AWAIT_ASYNC_MDN_RESPONSE.equals(map.get(FIELDS.STATE))) {
            return;
        }
        String storedState = existing.getString(FIELDS.STATE);
        if (storedState == null || !storedState.startsWith("msg_sent_mdn_")) {
            return;
        }
        map.remove(FIELDS.STATE);
        map.remove(FIELDS.STATE_MSG);
        map.remove(FIELDS.STATUS);
        if (logger.isInfoEnabled()) {
            logger.info("The MDN was processed before the sender recorded that it was waiting for it; keeping state "
                    + storedState + " for message " + map.get(FIELDS.MSG_ID));
        }
    }

    protected synchronized void persist(Message msg, Map<String, String> map) {
        String msgIdField = FIELDS.MSG_ID;
        String msgIdValue = map.get(msgIdField);
        try (Connection conn = dbHandler.getConnection()) {
            Statement s = conn.createStatement();
            // Parameterised existence check: msgIdValue is partner-controlled (the inbound
            // Message-ID header) so it must not be concatenated into the SQL.
            PreparedStatement selectStmt = conn.prepareStatement(
                    "SELECT * FROM " + tableName + " WHERE " + msgIdField + " = ?");
            selectStmt.setString(1, msgIdValue);
            ResultSet rs = selectStmt.executeQuery();
            ResultSetMetaData meta = rs.getMetaData();
            boolean isUpdate = rs.next(); // Record already exists so update
            if (logger.isTraceEnabled()) {
                logger.trace(
                        "\t\t *** Tracking record found: " + isUpdate + "\n\t\t *** Tracking record metadata: " + meta);
            }
            if (isUpdate) {
                keepOutcomeOfAnEarlierMdn(rs, map);
            }
            StringBuffer fieldStmt = new StringBuffer();
            StringBuffer valuesStmt = new StringBuffer();
            for (int i = 0; i < meta.getColumnCount(); i++) {
                String colName = meta.getColumnLabel(i + 1);
                if (colName.equalsIgnoreCase("id")) {
                    continue;
                } else if (colName.equalsIgnoreCase(FIELDS.UPDATE_DT)) {
                    // Ignore if not update mode
                    if (isUpdate) {
                        appendFieldForUpdate(colName, DateUtil.getSqlTimestamp(), fieldStmt, meta.getColumnType(i + 1));
                    }
                } else if (colName.equalsIgnoreCase(FIELDS.CREATE_DT)) {
                    if (isUpdate) {
                        map.remove(FIELDS.CREATE_DT);
                    } else {
                        appendFieldForInsert(colName, DateUtil.getSqlTimestamp(), fieldStmt, valuesStmt,
                                meta.getColumnType(i + 1));
                    }
                } else if (isUpdate) {
                    /*
                     * Only write unchanged field values. Map is field names in LOWER case so
                     * convert in case DB server returns column names in uppercase
                     */
                    String mapVal = map.get(colName.toLowerCase());
                    if (mapVal == null) {
                        continue;
                    }
                    String dbVal = rs.getString(colName);
                    if (dbVal != null && mapVal.equals(dbVal)) {
                        // Unchanged value so remove from map
                        continue;
                    }
                    appendFieldForUpdate(colName, mapVal, fieldStmt, meta.getColumnType(i + 1));
                } else {
                    // For new record add every field that is not NULL
                    String mapVal = map.get(colName.toLowerCase());
                    if (mapVal == null) {
                        continue;
                    }
                    appendFieldForInsert(colName, mapVal, fieldStmt, valuesStmt, meta.getColumnType(i + 1));
                }
            }
            if (fieldStmt.length() > 0) {
                String stmt = "";
                if (isUpdate) {
                    stmt = "UPDATE " + tableName + " SET " + fieldStmt.toString() + " WHERE " + FIELDS.MSG_ID + " = "
                            + formatField(map.get(msgIdField), Types.VARCHAR);
                } else {
                    stmt = "INSERT INTO " + tableName + " (" + fieldStmt.toString() + ") VALUES ("
                            + valuesStmt.toString() + ")";
                }
                if (s.executeUpdate(stmt) > 0) {
                    if (logger.isTraceEnabled()) {
                        logger.trace("Tracking record SQL statement: " + stmt);
                    }
                    if (logger.isDebugEnabled()) {
                        logger.debug("Tracking record successfully persisted to database: " + map);
                    }
                } else {
                    throw new OpenAS2Exception("Failed to persist tracking record to DB: " + map);
                }
            } else {
                if (logger.isInfoEnabled()) {
                    logger.info("No change from existing record in DB. Tracking record not updated: " + map);
                }
            }
        } catch (Exception e) {
            msg.setLogMsg("Failed to persist a tracking event: " + org.openas2.util.Logging.getExceptionMsg(e)
                    + " ::: Data map: " + map);
            logger.error(msg.getLogMsg(), e);
        }
    }

    /**
     * List messages, optionally bounded by CREATE_DT. Either bound may be null, in which case
     * that side is left open (a null "from" and null "to" together mean no date filter at all).
     *
     * @param from - lower bound (inclusive) on CREATE_DT, or null for no lower bound
     * @param to   - upper bound (inclusive) on CREATE_DT, or null for no upper bound
     */
    public ArrayList<HashMap<String, String>> listMessages(Timestamp from, Timestamp to) {

        ArrayList<HashMap<String, String>> rows = new ArrayList<HashMap<String, String>>();

        StringBuilder sql = new StringBuilder("SELECT " + FIELDS.MSG_ID
                + ",CREATE_DT,SENDER_ID,RECEIVER_ID,MSG_ID,FILE_NAME,ENCRYPTION_ALGORITHM,SIGNATURE_ALGORITHM,MDN_MODE,STATE FROM "
                + tableName);
        if (from != null) {
            sql.append(sql.indexOf(" WHERE ") < 0 ? " WHERE " : " AND ").append("CREATE_DT >= ?");
        }
        if (to != null) {
            sql.append(sql.indexOf(" WHERE ") < 0 ? " WHERE " : " AND ").append("CREATE_DT <= ?");
        }
        sql.append(" ORDER BY CREATE_DT DESC");

        try (Connection conn = dbHandler.getConnection();
                PreparedStatement s = conn.prepareStatement(sql.toString())) {
            int paramIndex = 1;
            if (from != null) {
                s.setTimestamp(paramIndex++, from);
            }
            if (to != null) {
                s.setTimestamp(paramIndex++, to);
            }
            try (ResultSet rs = s.executeQuery()) {
                ResultSetMetaData meta = rs.getMetaData();
                while (rs.next()) {
                    HashMap<String, String> row = new HashMap<String, String>();
                    for (int i = 1; i <= meta.getColumnCount(); i++) {
                        String key = meta.getColumnName(i);
                        String value = rs.getString(key);
                        row.put(key, value);
                    }
                    rows.add(row);
                }
            }
        } catch (Exception e) {
            logger.error("Failed to list messages between " + from + " and " + to, e);
        }
        return rows;
    }

    public HashMap<String, String> showMessage(String msg_id) {

        HashMap<String, String> row = new HashMap<String, String>();
        try (Connection conn = dbHandler.getConnection()) {
            PreparedStatement s = conn
                    .prepareStatement("SELECT * FROM " + tableName + " WHERE " + FIELDS.MSG_ID + " = ?");
            s.setString(1, msg_id);
            ResultSet rs = s.executeQuery();
            ResultSetMetaData meta = rs.getMetaData();
            while (rs.next()) {
                for (int i = 1; i <= meta.getColumnCount(); i++) {
                    String key = meta.getColumnName(i);
                    String value = rs.getString(key);
                    row.put(key, value);
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
        return row;
    }

    /**
     * Looks up the stored MDN file path for a message identified by its payload filename (matched
     * against either the received file name or the sent file name). If more than one message shares
     * the filename the most recently created one is returned.
     *
     * @param filename - the payload file name to search for
     * @return the stored MDN file path, or null if there is no match with a recorded MDN path
     */
    public String getMdnFilePath(String filename) {
        String sql = "SELECT " + FIELDS.MDN_FILE_PATH + " FROM " + tableName
                + " WHERE (" + FIELDS.FILE_NAME + " = ? OR " + FIELDS.SENT_FILE_NAME + " = ?)"
                + " AND " + FIELDS.MDN_FILE_PATH + " IS NOT NULL"
                + " ORDER BY " + FIELDS.CREATE_DT + " DESC";
        try (Connection conn = dbHandler.getConnection();
                PreparedStatement s = conn.prepareStatement(sql)) {
            s.setString(1, filename);
            s.setString(2, filename);
            try (ResultSet rs = s.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        } catch (Exception e) {
            logger.error("Failed to look up MDN file path for filename: " + filename, e);
            return null;
        }
    }

    /**
     * Looks up the stored MDN file path for a message identified by its AS2 message ID. Rows with no
     * recorded MDN path are ignored. The message ID is unique in the schema (msg_id_unique), so at
     * most one row can match and no ordering is needed to make the result deterministic.
     *
     * @param msgId - the AS2 message ID of the message the MDN was returned for
     * @return the stored MDN file path, or null if there is no match with a recorded MDN path
     */
    public String getMdnFilePathByMessageId(String msgId) {
        if (msgId == null || msgId.length() == 0) {
            return null;
        }
        String sql = "SELECT " + FIELDS.MDN_FILE_PATH + " FROM " + tableName
                + " WHERE " + FIELDS.MSG_ID + " = ?"
                + " AND " + FIELDS.MDN_FILE_PATH + " IS NOT NULL";
        try (Connection conn = dbHandler.getConnection();
                PreparedStatement s = conn.prepareStatement(sql)) {
            s.setString(1, msgId);
            try (ResultSet rs = s.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        } catch (Exception e) {
            logger.error("Failed to look up MDN file path for message ID: " + msgId, e);
            return null;
        }
    }

    /**
     * Returns the ID, state, status and creation time of every message created between two days, inclusive.
     *
     * @param map - holds "startDate" and "endDate", each a day in the form yyyy-MM-dd
     * @return the matching rows, keyed by column name
     * @throws IllegalArgumentException if either date is missing or not a day in the form yyyy-MM-dd
     */
    public ArrayList<HashMap<String, String>> getDataCharts(HashMap<String, String> map) {
        /*
         * The dates come from the caller (the REST API passes query parameters through), so they are parsed into
         * timestamps and bound as parameters rather than placed in the SQL text, where a crafted value could run
         * statements of its own against the tracking database.
         */
        Timestamp from = Timestamp.valueOf(parseDay(map.get("startDate"), "startDate").atStartOfDay());
        Timestamp to = Timestamp.valueOf(parseDay(map.get("endDate"), "endDate").atTime(23, 59, 59));
        ArrayList<HashMap<String, String>> rows = new ArrayList<HashMap<String, String>>();
        String sql = "SELECT " + FIELDS.MSG_ID + ",STATE,STATUS,CREATE_DT FROM " + tableName + " WHERE CREATE_DT BETWEEN ? AND ?";
        try (Connection conn = dbHandler.getConnection();
                PreparedStatement s = conn.prepareStatement(sql)) {
            s.setTimestamp(1, from);
            s.setTimestamp(2, to);
            try (ResultSet rs = s.executeQuery()) {
                ResultSetMetaData meta = rs.getMetaData();
                while (rs.next()) {
                    HashMap<String, String> row = new HashMap<String, String>();
                    for (int i = 1; i <= meta.getColumnCount(); i++) {
                        String key = meta.getColumnName(i);
                        String value = rs.getString(key);
                        row.put(key, value);
                    }
                    rows.add(row);
                }
            }
        } catch (Exception e) {
            logger.error("Failed to read the chart data from the tracking database: " + org.openas2.util.Logging.getExceptionMsg(e), e);
        }
        return rows;
    }

    private static LocalDate parseDay(String value, String name) {
        if (value == null) {
            throw new IllegalArgumentException(name + " must be supplied as a day in the form yyyy-MM-dd");
        }
        try {
            return LocalDate.parse(value.trim());
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException(name + " must be a day in the form yyyy-MM-dd", e);
        }
    }

    private String formatField(String value, int dataType) {
        if (value == null) {
            return "NULL";
        }
        switch (dataType) {
        case Types.BIGINT:
        case Types.DECIMAL:
        case Types.DOUBLE:
        case Types.FLOAT:
        case Types.INTEGER:
        case Types.NUMERIC:
        case Types.REAL:
        case Types.SMALLINT:
        case Types.BINARY:
        case Types.TINYINT:
            // case Types.ROWID:
            return value;
        case Types.TIME_WITH_TIMEZONE:
        case Types.TIMESTAMP_WITH_TIMEZONE:
        case Types.DATE:
        case Types.TIME:
        case Types.TIMESTAMP:
            if ("oracle".equalsIgnoreCase(dbPlatform)) {
                if (value.length() > 19) {
                    return ("TO_TIMESTAMP('" + value + "','YYYY-MM-DD HH24:MI:SS.FF')");
                } else {
                    return ("TO_DATE('" + value + "','YYYY-MM-DD HH24:MI:SS')");
                }
            } else if ("mssql".equalsIgnoreCase(dbPlatform)) {
                return ("CAST('" + value + "' AS DATETIME)");
            } else {
                return "'" + value + "'";
            }
        }
        // Must be some kind of string value if it gets here
        return "'" + value.replaceAll("'", sqlEscapeChar + "'") + "'";
    }

    private void appendFieldForUpdate(String name, String value, StringBuffer sb, int dataType) {
        if (sb.length() > 0) {
            sb.append(",");
        }
        sb.append(name).append("=").append(formatField(value, dataType));
    }

    private void appendFieldForInsert(String name, String value, StringBuffer names, StringBuffer values,
            int dataType) {
        if (names.length() > 0) {
            names.append(",");
            values.append(",");
        }
        names.append(name);
        values.append(formatField(value, dataType));
    }

    public boolean isRunning() {
        return isRunning;
    }

    public void start() throws OpenAS2Exception {
        startWriter();
        if (useEmbeddedDB) {
            dbHandler = new EmbeddedDBHandler();
        } else {
            dbHandler = new ExternalDBHandler();
        }
        dbHandler.start(jdbcConnectString, dbUser, dbPwd, getParameters());
        upgradeSchema();
        isRunning = true;

    }

    /**
     * Brings an existing tracking table up to date with the columns added after it was first released. A database
     * created by an older version, including the prebuilt one shipped in the distribution, has no MDN_FILE_PATH
     * column, so every MDN lookup and the MDN download endpoint fail ("Column MDN_FILE_PATH not found"). The
     * embedded H2 database is altered in place; for an external database the statement to run is logged instead,
     * since the column type and the right to alter the schema depend on the installation.
     */
    void upgradeSchema() {
        String column = FIELDS.MDN_FILE_PATH;
        try (Connection conn = dbHandler.getConnection()) {
            DatabaseMetaData meta = conn.getMetaData();
            if (!exists(meta, null) || exists(meta, column)) {
                // No table yet (created from the DDL later) or already up to date
                return;
            }
            String alter = "ALTER TABLE " + tableName + " ADD COLUMN " + column + " " + (useEmbeddedDB ? "LONGVARCHAR" : "VARCHAR(4096)");
            if (useEmbeddedDB) {
                try (Statement s = conn.createStatement()) {
                    s.execute(alter);
                }
                logger.warn("Added the missing column " + column + " to the message tracking table " + tableName
                        + " (the database was created by an older version). MDNs received before this are not linked to their file.");
            } else {
                logger.error("The message tracking table " + tableName + " has no " + column + " column, so MDN lookups and"
                        + " downloads will fail. Add it with a statement suited to the database, for example: " + alter);
            }
        } catch (Exception e) {
            logger.error("Could not check or upgrade the message tracking table " + tableName + ": " + e.getMessage(), e);
        }
    }

    /**
     * @param column - null to check the table itself
     */
    private boolean exists(DatabaseMetaData meta, String column) throws SQLException {
        // Identifier case depends on the database (H2 stores unquoted names in upper case)
        for (String table : new String[] {tableName, tableName.toUpperCase(Locale.ROOT), tableName.toLowerCase(Locale.ROOT)}) {
            if (column == null) {
                try (ResultSet rs = meta.getTables(null, null, table, null)) {
                    if (rs.next()) {
                        return true;
                    }
                }
                continue;
            }
            for (String col : new String[] {column.toUpperCase(Locale.ROOT), column.toLowerCase(Locale.ROOT)}) {
                try (ResultSet rs = meta.getColumns(null, null, table, col)) {
                    if (rs.next()) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    public void stop() {
        stopWriter();
        dbHandler.stop();
    }

    @Override
    public boolean healthcheck(List<String> failures) {
        try (Connection conn = dbHandler.getConnection()) {
            Statement s = conn.createStatement();
            s.executeQuery("SELECT COUNT(*) FROM " + tableName);
        } catch (Exception e) {
            failures.add(this.getClass().getSimpleName() + " - Failed to check DB tracking module connection to DB: "
                    + e.getMessage() + " :: Connect String: " + jdbcConnectString);
            return false;
        }
        return true;
    }

}
