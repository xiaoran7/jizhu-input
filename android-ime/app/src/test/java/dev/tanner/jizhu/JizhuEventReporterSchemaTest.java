package dev.tanner.jizhu;

import org.junit.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

public class JizhuEventReporterSchemaTest {
    private static void exec(Connection connection, String sql) {
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
        } catch (SQLException error) {
            throw new AssertionError("Failed to execute SQL: " + sql, error);
        }
    }

    private static List<String> explainQueryPlan(Connection connection, String query) throws SQLException {
        List<String> details = new ArrayList<>();
        try (Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("EXPLAIN QUERY PLAN " + query)) {
            while (rs.next()) {
                details.add(rs.getString("detail"));
            }
        }
        return details;
    }

    private static String indexSql(Connection connection, String indexName) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT sql FROM sqlite_master WHERE type = 'index' AND name = ?")) {
            statement.setString(1, indexName);
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    private static void assertVoiceIndexAndPlan(Connection connection) throws SQLException {
        String voiceIndexSql = indexSql(connection, "idx_events_voice");
        assertNotNull("idx_events_voice should exist", voiceIndexSql);
        assertTrue("idx_events_voice should be a partial index on voice = 1: " + voiceIndexSql,
                voiceIndexSql.contains("ON events(voice) WHERE voice = 1"));
        assertNotNull("pending index should be preserved", indexSql(connection, "pending"));

        List<String> plan = explainQueryPlan(connection, JizhuEventReporter.SUGGEST_QUERY);
        String combined = String.join("\n", plan);
        assertTrue("Expected suggest query to use idx_events_voice, got:\n" + combined,
                combined.contains("SEARCH events USING INDEX idx_events_voice"));
        assertFalse("Expected suggest query to avoid TEMP B-TREE, got:\n" + combined,
                combined.contains("TEMP B-TREE"));

        List<String> uploadPlan = explainQueryPlan(connection,
                "SELECT id, body, voice FROM events WHERE destination='https://example.invalid' ORDER BY occurred, rowid LIMIT 1");
        String combinedUpload = String.join("\n", uploadPlan);
        assertTrue("Expected upload query to still use pending index, got:\n" + combinedUpload,
                combinedUpload.contains("SEARCH events USING INDEX pending"));
    }

    @Test public void schemaVersionIsFour() {
        assertEquals(4, JizhuEventReporter.SCHEMA_VERSION);
    }

    @Test public void freshVersion4DatabaseCreatesVoicePartialIndexAndUsesItForSuggest() throws Exception {
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite::memory:")) {
            JizhuEventReporter.createSchema(sql -> exec(connection, sql));
            assertVoiceIndexAndPlan(connection);

            for (int i = 0; i < 250; i++) {
                exec(connection, "INSERT INTO events(id, occurred, destination, body, voice, english) VALUES("
                        + "'typing-" + i + "', " + (1000 + i) + ", NULL, '{\"t\":" + i + "}', 0, 0)");
            }
            for (int i = 0; i < 205; i++) {
                exec(connection, "INSERT INTO events(id, occurred, destination, body, voice, english) VALUES("
                        + "'voice-" + i + "', " + (2000 + i) + ", NULL, '{\"v\":" + i + "}', 1, 0)");
            }

            List<String> bodies = new ArrayList<>();
            try (Statement statement = connection.createStatement();
                 ResultSet rs = statement.executeQuery(JizhuEventReporter.SUGGEST_QUERY)) {
                while (rs.next()) {
                    bodies.add(rs.getString(2));
                }
            }
            assertEquals(200, bodies.size());
            assertEquals("{\"v\":204}", bodies.get(0));
            assertEquals("{\"v\":5}", bodies.get(199));
        }
    }

    @Test public void upgradeFromVersion3CreatesVoicePartialIndexWithoutLosingRows() throws Exception {
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite::memory:")) {
            exec(connection, JizhuEventReporter.CREATE_EVENTS_TABLE_SQL);
            exec(connection, JizhuEventReporter.CREATE_PENDING_INDEX_SQL);
            exec(connection, "INSERT INTO events(id, occurred, destination, body, voice, english) "
                    + "VALUES('t1', 100, 'https://example.invalid', '{\"typing\":1}', 0, 0)");
            exec(connection, "INSERT INTO events(id, occurred, destination, body, voice, english) "
                    + "VALUES('v1', 200, NULL, '{\"voice\":1}', 1, 0)");
            assertNull(indexSql(connection, "idx_events_voice"));

            List<String> beforePlan = explainQueryPlan(connection, JizhuEventReporter.SUGGEST_QUERY);
            assertTrue("Unindexed v3 database should scan events",
                    String.join("\n", beforePlan).contains("SCAN events"));

            JizhuEventReporter.upgradeSchema(3, sql -> exec(connection, sql));
            assertVoiceIndexAndPlan(connection);

            // Re-running v3 upgrade is idempotent thanks to IF NOT EXISTS.
            JizhuEventReporter.upgradeSchema(3, sql -> exec(connection, sql));
            // Running v4 upgrade is a no-op.
            List<String> v4Statements = new ArrayList<>();
            JizhuEventReporter.upgradeSchema(4, v4Statements::add);
            assertTrue(v4Statements.isEmpty());

            try (Statement statement = connection.createStatement();
                 ResultSet rs = statement.executeQuery("SELECT COUNT(*) FROM events")) {
                assertTrue(rs.next());
                assertEquals(2, rs.getInt(1));
            }
            try (Statement statement = connection.createStatement();
                 ResultSet rs = statement.executeQuery(JizhuEventReporter.SUGGEST_QUERY)) {
                assertTrue(rs.next());
                assertEquals(200L, rs.getLong(1));
                assertEquals("{\"voice\":1}", rs.getString(2));
                assertFalse(rs.next());
            }
        }
    }

    @Test public void upgradeFromVersion1AndVersion2ReachVersion4Cleanly() throws Exception {
        try (Connection v1 = DriverManager.getConnection("jdbc:sqlite::memory:")) {
            exec(v1, "CREATE TABLE events(id TEXT PRIMARY KEY, occurred INTEGER NOT NULL, destination TEXT, body TEXT NOT NULL)");
            exec(v1, JizhuEventReporter.CREATE_PENDING_INDEX_SQL);
            exec(v1, "INSERT INTO events(id, occurred, destination, body) VALUES('legacy-1', 100, NULL, '{}')");

            JizhuEventReporter.upgradeSchema(1, sql -> exec(v1, sql));
            assertVoiceIndexAndPlan(v1);

            try (Statement statement = v1.createStatement();
                 ResultSet rs = statement.executeQuery("SELECT voice, english FROM events WHERE id = 'legacy-1'")) {
                assertTrue(rs.next());
                assertEquals(0, rs.getInt(1));
                assertEquals(0, rs.getInt(2));
            }
        }

        try (Connection v2 = DriverManager.getConnection("jdbc:sqlite::memory:")) {
            exec(v2, "CREATE TABLE events(id TEXT PRIMARY KEY, occurred INTEGER NOT NULL, destination TEXT, body TEXT NOT NULL, voice INTEGER NOT NULL DEFAULT 0)");
            exec(v2, JizhuEventReporter.CREATE_PENDING_INDEX_SQL);
            exec(v2, "INSERT INTO events(id, occurred, destination, body, voice) VALUES('legacy-2', 150, NULL, '{\"v\":2}', 1)");

            JizhuEventReporter.upgradeSchema(2, sql -> exec(v2, sql));
            assertVoiceIndexAndPlan(v2);

            try (Statement statement = v2.createStatement();
                 ResultSet rs = statement.executeQuery(JizhuEventReporter.SUGGEST_QUERY)) {
                assertTrue(rs.next());
                assertEquals(150L, rs.getLong(1));
                assertEquals("{\"v\":2}", rs.getString(2));
            }
        }
    }
}
