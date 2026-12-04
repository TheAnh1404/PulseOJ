package com.vku.pulseoj.backend.db;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.github.cdimascio.dotenv.Dotenv;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

/**
 * [TV1] Neon Serverless PostgreSQL HikariCP Connection Pool Manager.
 * Reads NEON_DB_URL from .env file or system environment variables.
 * Automatically initializes the database schema upon first launch.
 */
public class NeonDataSourceConfig {

    private static final Logger logger = LoggerFactory.getLogger(NeonDataSourceConfig.class);

    private static volatile HikariDataSource dataSource;
    private static volatile boolean isInitialized = false;
    private static volatile boolean isMockMode = false;

    private NeonDataSourceConfig() {}

    /**
     * Initializes the HikariCP pool. Thread-safe singleton initialization.
     */
    public static synchronized void init() {
        if (isInitialized) {
            return;
        }

        Dotenv dotenv = null;
        try {
            dotenv = Dotenv.configure().ignoreIfMissing().load();
            if (dotenv.get("NEON_DB_URL") == null) {
                // Check parent directory if running from a submodule (e.g. backend/ or frontend/)
                dotenv = Dotenv.configure().directory("../").ignoreIfMissing().load();
            }
        } catch (Exception e) {
            logger.debug("Dotenv file not found, checking system properties/env: {}", e.getMessage());
        }

        String dbUrl = getEnvValue(dotenv, "NEON_DB_URL");
        String dbUser = getEnvValue(dotenv, "NEON_DB_USER");
        String dbPassword = getEnvValue(dotenv, "NEON_DB_PASSWORD");
        String mockFlag = getEnvValue(dotenv, "PULSE_OFFLINE_MOCK_DB");

        if ("true".equalsIgnoreCase(mockFlag) || dbUrl == null || dbUrl.isBlank() || dbUrl.contains("<endpoint>")) {
            logger.warn("===============================================================================");
            logger.warn("No active NEON_DB_URL configured in .env. Running in Memory/Mock Fallback Mode.");
            logger.warn("Set NEON_DB_URL in .env to connect to your Neon PostgreSQL Cloud instance.");
            logger.warn("===============================================================================");
            isMockMode = true;
            isInitialized = true;
            return;
        }

        // Auto-normalize URI if provided in postgresql:// format or with embedded credentials
        if (dbUrl.startsWith("postgresql://") || dbUrl.startsWith("postgres://") || dbUrl.startsWith("jdbc:postgresql://")) {
            String rawUri = dbUrl.startsWith("jdbc:") ? dbUrl.substring(5) : dbUrl;
            try {
                java.net.URI uri = new java.net.URI(rawUri);
                String userInfo = uri.getUserInfo();
                if (userInfo != null && userInfo.contains(":")) {
                    String[] userPass = userInfo.split(":", 2);
                    if ((dbUser == null || dbUser.isBlank()) && userPass.length > 0) {
                        dbUser = java.net.URLDecoder.decode(userPass[0], java.nio.charset.StandardCharsets.UTF_8);
                    }
                    if ((dbPassword == null || dbPassword.isBlank()) && userPass.length > 1) {
                        dbPassword = java.net.URLDecoder.decode(userPass[1], java.nio.charset.StandardCharsets.UTF_8);
                    }
                }

                String host = uri.getHost();
                int port = uri.getPort() > 0 ? uri.getPort() : 5432;
                String path = uri.getPath();
                String query = uri.getQuery();

                StringBuilder normalized = new StringBuilder("jdbc:postgresql://")
                        .append(host)
                        .append(":").append(port)
                        .append(path != null && !path.isBlank() ? path : "/neondb");

                // Preserve or enforce sslmode=require
                if (query != null && !query.isBlank()) {
                    // Filter out channel_binding if present (can cause issues with some jdbc driver versions)
                    String[] qParams = query.split("&");
                    StringBuilder cleanQuery = new StringBuilder();
                    for (String qp : qParams) {
                        if (!qp.startsWith("channel_binding=")) {
                            if (cleanQuery.length() > 0) cleanQuery.append("&");
                            cleanQuery.append(qp);
                        }
                    }
                    if (cleanQuery.length() > 0) {
                        normalized.append("?").append(cleanQuery);
                        if (!cleanQuery.toString().contains("sslmode=")) {
                            normalized.append("&sslmode=require");
                        }
                    } else {
                        normalized.append("?sslmode=require");
                    }
                } else {
                    normalized.append("?sslmode=require");
                }
                dbUrl = normalized.toString();
                logger.info("Normalized Neon JDBC URL: {}", sanitizeUrlForLog(dbUrl));
            } catch (Exception ex) {
                logger.debug("URI normalization note: {}", ex.getMessage());
                if (!dbUrl.startsWith("jdbc:")) {
                    dbUrl = "jdbc:" + dbUrl;
                }
            }
        }

        try {
            HikariConfig config = new HikariConfig();
            config.setPoolName("PulseOJ-Neon-Pool");
            config.setJdbcUrl(dbUrl);

            if (dbUser != null && !dbUser.isBlank()) {
                config.setUsername(dbUser);
            }
            if (dbPassword != null && !dbPassword.isBlank()) {
                config.setPassword(dbPassword);
            }

            // Connection Pool parameters tailored for Neon Serverless PostgreSQL
            config.setMaximumPoolSize(10);
            config.setMinimumIdle(2);
            config.setIdleTimeout(30000); // 30s
            config.setMaxLifetime(600000); // 10 min
            config.setConnectionTimeout(10000); // 10s
            config.setLeakDetectionThreshold(15000);

            // PostgreSQL optimizations
            config.addDataSourceProperty("cachePrepStmts", "true");
            config.addDataSourceProperty("prepStmtCacheSize", "250");
            config.addDataSourceProperty("prepStmtCacheSqlLimit", "2048");
            config.addDataSourceProperty("sslmode", "require");

            dataSource = new HikariDataSource(config);
            logger.info("Successfully established HikariCP pool to Neon PostgreSQL: {}", sanitizeUrlForLog(dbUrl));

            // Execute schema.sql to ensure tables exist
            executeSchemaInit();
            ensureProblemScheduleColumns();

            isInitialized = true;
            isMockMode = false;
        } catch (Exception e) {
            logger.error("Failed to connect to Neon PostgreSQL. Falling back to Mock DB: {}", e.getMessage(), e);
            if (dataSource != null && !dataSource.isClosed()) {
                try {
                    dataSource.close();
                } catch (Exception closeEx) {
                    logger.debug("Error closing partial HikariCP pool: {}", closeEx.getMessage());
                }
            }
            dataSource = null;
            isMockMode = true;
            isInitialized = true;
        }
    }

    private static String getEnvValue(Dotenv dotenv, String key) {
        String sysProp = System.getProperty(key);
        if (sysProp != null && !sysProp.isBlank()) {
            return sysProp;
        }
        String sysEnv = System.getenv(key);
        if (sysEnv != null && !sysEnv.isBlank()) {
            return sysEnv;
        }
        if (dotenv != null) {
            String val = dotenv.get(key);
            if (val != null && !val.isBlank()) {
                return val;
            }
        }
        return null;
    }

    public static synchronized Connection getConnection() throws SQLException {
        if (!isInitialized) {
            init();
        }
        if (isMockMode || dataSource == null) {
            throw new SQLException("Database is running in Mock Mode (No direct JDBC connection)");
        }
        return dataSource.getConnection();
    }

    public static DataSource getDataSource() {
        if (!isInitialized) {
            init();
        }
        return dataSource;
    }

    public static boolean isMockMode() {
        if (!isInitialized) {
            init();
        }
        return isMockMode;
    }

    /**
     * Tests whether a live JDBC connection to Neon PostgreSQL is available and responsive.
     *
     * @return true iff not in mock mode and a connection check succeeds
     */
    public static boolean testConnection() {
        if (isMockMode()) {
            return false;
        }
        try (Connection conn = getConnection();
             Statement stmt = conn.createStatement()) {
            if (!conn.isValid(3)) {
                return false;
            }
            stmt.execute("SELECT 1");
            return true;
        } catch (SQLException e) {
            logger.warn("Database connection test failed: {}", e.getMessage());
            return false;
        }
    }

    /**
     * Executes the schema.sql script to ensure tables and indexes are created.
     */
    private static void executeSchemaInit() {
        Path schemaPath = Paths.get("schema.sql");
        if (!Files.exists(schemaPath)) {
            schemaPath = Paths.get("../schema.sql");
        }

        if (Files.exists(schemaPath)) {
            logger.info("Executing database schema migration from: {}", schemaPath.toAbsolutePath());
            try (Connection conn = dataSource.getConnection();
                 Statement stmt = conn.createStatement()) {
                String sqlContent = Files.readString(schemaPath, StandardCharsets.UTF_8);
                List<String> statements = splitSqlStatements(sqlContent);
                for (String sql : statements) {
                    try {
                        stmt.execute(sql);
                    } catch (SQLException ex) {
                        logger.debug("Schema statement execution note: {}", ex.getMessage());
                    }
                }
                logger.info("Database schema initialized successfully.");
            } catch (Exception e) {
                logger.warn("Could not execute schema migration: {}", e.getMessage());
            }
        } else {
            logger.info("schema.sql not found at project root. Skipping automatic migration.");
        }
    }

    /**
     * Ensures problem schedule columns exist even when schema.sql is unavailable in the working directory.
     */
    private static void ensureProblemScheduleColumns() {
        if (dataSource == null) {
            return;
        }
        try (Connection conn = dataSource.getConnection();
             Statement stmt = conn.createStatement()) {
            stmt.execute("ALTER TABLE problems ADD COLUMN IF NOT EXISTS available_from TIMESTAMP WITH TIME ZONE");
            stmt.execute("ALTER TABLE problems ADD COLUMN IF NOT EXISTS available_until TIMESTAMP WITH TIME ZONE");
        } catch (SQLException e) {
            logger.debug("Schedule column migration note: {}", e.getMessage());
        }
    }

    /**
     * Splits SQL text on semicolons while ignoring SQL line comments (--)
     * and semicolons inside single-quoted string literals (including '' escapes).
     */
    private static List<String> splitSqlStatements(String sqlContent) {
        List<String> statements = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean inSingleQuote = false;
        int len = sqlContent.length();

        for (int i = 0; i < len; i++) {
            char c = sqlContent.charAt(i);

            if (inSingleQuote) {
                current.append(c);
                if (c == '\'') {
                    if (i + 1 < len && sqlContent.charAt(i + 1) == '\'') {
                        current.append('\'');
                        i++;
                    } else {
                        inSingleQuote = false;
                    }
                }
                continue;
            }

            if (c == '-' && i + 1 < len && sqlContent.charAt(i + 1) == '-') {
                i += 2;
                while (i < len && sqlContent.charAt(i) != '\n') {
                    i++;
                }
                if (i < len && sqlContent.charAt(i) == '\n') {
                    current.append('\n');
                }
                continue;
            }

            if (c == '\'') {
                inSingleQuote = true;
                current.append(c);
            } else if (c == ';') {
                String trimmed = current.toString().trim();
                if (!trimmed.isEmpty()) {
                    statements.add(trimmed);
                }
                current.setLength(0);
            } else {
                current.append(c);
            }
        }

        String trailing = current.toString().trim();
        if (!trailing.isEmpty()) {
            statements.add(trailing);
        }
        return statements;
    }

    private static String sanitizeUrlForLog(String url) {
        if (url == null) {
            return "null";
        }
        return url.replaceAll("://[^/@]+@", "://***@");
    }

    public static synchronized void close() {
        if (dataSource != null && !dataSource.isClosed()) {
            dataSource.close();
            logger.info("HikariCP connection pool closed.");
        }
        dataSource = null;
        isMockMode = false;
        isInitialized = false;
    }
}
