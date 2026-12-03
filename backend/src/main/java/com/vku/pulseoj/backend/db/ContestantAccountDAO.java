package com.vku.pulseoj.backend.db;

import com.vku.pulseoj.common.dto.ContestantDTO;
import org.mindrot.jbcrypt.BCrypt;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * [TV1] Data Access Object for Contestant Accounts.
 * Performs BCrypt password hashing and authentication with Neon PostgreSQL.
 * Provides in-memory fallback cache if offline or in mock mode.
 */
public class ContestantAccountDAO {

    private static final Logger logger = LoggerFactory.getLogger(ContestantAccountDAO.class);
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final String PASSWORD_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";
    private static final int BATCH_PASSWORD_LENGTH = 10;

    public record BatchCreatedContestant(ContestantDTO contestant, String rawPassword) {}

    // In-memory fallback repository for mock/offline mode
    private static final Object MOCK_LOCK = new Object();
    private static final Map<String, MockContestant> MOCK_STORE_BY_USERNAME = new ConcurrentHashMap<>();
    private static final Map<Integer, MockContestant> MOCK_STORE_BY_ID = new ConcurrentHashMap<>();
    private static final AtomicInteger MOCK_ID_GEN = new AtomicInteger(100);

    static {
        // Seed initial default mock accounts
        seedMockAccount("student01", "password123", "Nguyen Van A");
        seedMockAccount("student02", "password123", "Tran Thi B");
        seedMockAccount("student03", "password123", "Le Van C");
    }

    private static void seedMockAccount(String username, String rawPassword, String fullName) {
        int id = MOCK_ID_GEN.incrementAndGet();
        String hash = BCrypt.hashpw(rawPassword, BCrypt.gensalt(10));
        MockContestant mock = new MockContestant(id, username, hash, fullName, false, Instant.now());
        MOCK_STORE_BY_USERNAME.put(username, mock);
        MOCK_STORE_BY_ID.put(id, mock);
    }

    /**
     * Authenticates a user by username and raw password.
     * Returns ContestantDTO if valid and not locked; returns null if invalid.
     */
    public ContestantDTO authenticate(String username, String rawPassword) {
        if (username == null || username.isBlank() || rawPassword == null) {
            return null;
        }
        String normalizedUsername = username.trim();

        if (NeonDataSourceConfig.isMockMode()) {
            MockContestant mock = MOCK_STORE_BY_USERNAME.get(normalizedUsername);
            if (mock != null && !mock.isLocked && safeCheckPassword(rawPassword, mock.passwordHash, normalizedUsername)) {
                return new ContestantDTO(mock.id, mock.username, mock.fullName, mock.isLocked, mock.createdAt);
            }
            return null;
        }

        String sql = "SELECT id, username, password_hash, full_name, is_locked, created_at " +
                     "FROM contestants WHERE username = ?";
        try (Connection conn = NeonDataSourceConfig.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, normalizedUsername);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    boolean locked = rs.getBoolean("is_locked");
                    if (locked) {
                        logger.warn("Contestant [{}] attempted login but account is locked.", normalizedUsername);
                        return null;
                    }

                    String storedHash = rs.getString("password_hash");
                    if (safeCheckPassword(rawPassword, storedHash, normalizedUsername)) {
                        Timestamp ts = rs.getTimestamp("created_at");
                        Instant created = (ts != null) ? ts.toInstant() : Instant.now();
                        return new ContestantDTO(
                                rs.getInt("id"),
                                rs.getString("username"),
                                rs.getString("full_name"),
                                locked,
                                created
                        );
                    }
                }
            }
        } catch (SQLException e) {
            logger.error("Error during authentication for username [{}]: {}", normalizedUsername, e.getMessage());
        }
        return null;
    }

    private boolean safeCheckPassword(String rawPassword, String storedHash, String username) {
        if (storedHash == null || storedHash.isBlank()) {
            return false;
        }
        try {
            return BCrypt.checkpw(rawPassword, storedHash);
        } catch (IllegalArgumentException e) {
            logger.warn("Invalid BCrypt hash stored for contestant [{}]: {}", username, e.getMessage());
            return false;
        }
    }

    /**
     * Creates a new contestant account with BCrypt password hashing.
     */
    public ContestantDTO createContestant(String username, String rawPassword, String fullName) throws Exception {
        if (username == null || username.isBlank() || rawPassword == null || rawPassword.isBlank()) {
            throw new IllegalArgumentException("Username and password must not be empty");
        }

        String trimmedUsername = username.trim();
        String trimmedFullName = (fullName == null || fullName.isBlank()) ? trimmedUsername : fullName.trim();
        String passwordHash = BCrypt.hashpw(rawPassword, BCrypt.gensalt(10));

        if (NeonDataSourceConfig.isMockMode()) {
            synchronized (MOCK_LOCK) {
                if (MOCK_STORE_BY_USERNAME.containsKey(trimmedUsername)) {
                    throw new IllegalStateException("Contestant username already exists: " + trimmedUsername);
                }
                int id = MOCK_ID_GEN.incrementAndGet();
                MockContestant mock = new MockContestant(id, trimmedUsername, passwordHash, trimmedFullName, false, Instant.now());
                MOCK_STORE_BY_USERNAME.put(trimmedUsername, mock);
                MOCK_STORE_BY_ID.put(id, mock);
                return new ContestantDTO(id, trimmedUsername, trimmedFullName, false, mock.createdAt);
            }
        }

        String sql = "INSERT INTO contestants (username, password_hash, full_name, is_locked) " +
                     "VALUES (?, ?, ?, FALSE) RETURNING id, created_at";
        try (Connection conn = NeonDataSourceConfig.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, trimmedUsername);
            ps.setString(2, passwordHash);
            ps.setString(3, trimmedFullName);

            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    int id = rs.getInt("id");
                    Timestamp ts = rs.getTimestamp("created_at");
                    Instant created = (ts != null) ? ts.toInstant() : Instant.now();
                    return new ContestantDTO(id, trimmedUsername, trimmedFullName, false, created);
                }
            }
        } catch (SQLException e) {
            if ("23505".equals(e.getSQLState())) {
                throw new IllegalStateException("Contestant username already exists: " + trimmedUsername, e);
            }
            throw e;
        }
        throw new SQLException("Failed to retrieve generated key for created contestant");
    }

    /**
     * Resets the password of an existing contestant using BCrypt (cost 10).
     */
    public boolean resetPassword(int contestantId, String newRawPassword) {
        if (contestantId <= 0 || newRawPassword == null || newRawPassword.isBlank()) {
            logger.warn("Invalid arguments for resetPassword: contestantId={}", contestantId);
            return false;
        }

        String passwordHash = BCrypt.hashpw(newRawPassword, BCrypt.gensalt(10));

        if (NeonDataSourceConfig.isMockMode()) {
            synchronized (MOCK_LOCK) {
                MockContestant mock = MOCK_STORE_BY_ID.get(contestantId);
                if (mock != null) {
                    mock.passwordHash = passwordHash;
                    return true;
                }
                return false;
            }
        }

        String sql = "UPDATE contestants SET password_hash = ? WHERE id = ?";
        try (Connection conn = NeonDataSourceConfig.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, passwordHash);
            ps.setInt(2, contestantId);
            return ps.executeUpdate() > 0;
        } catch (SQLException e) {
            logger.error("Failed to reset password for contestant {}: {}", contestantId, e.getMessage());
            return false;
        }
    }

    /**
     * Atomically creates a batch of contestants with randomly generated strong passwords.
     * Each element of usernameAndFullNames is {username, fullName}.
     */
    public List<BatchCreatedContestant> createContestantsBatch(List<String[]> usernameAndFullNames) throws Exception {
        if (usernameAndFullNames == null || usernameAndFullNames.isEmpty()) {
            return new ArrayList<>();
        }

        record PreparedEntry(String username, String fullName, String rawPassword, String passwordHash) {}

        List<PreparedEntry> prepared = new ArrayList<>(usernameAndFullNames.size());
        Set<String> seenUsernames = new HashSet<>();

        for (String[] entry : usernameAndFullNames) {
            if (entry == null || entry.length < 1 || entry[0] == null || entry[0].isBlank()) {
                throw new IllegalArgumentException("Each batch entry must include a non-blank username");
            }
            String trimmedUsername = entry[0].trim();
            if (!seenUsernames.add(trimmedUsername)) {
                throw new IllegalArgumentException("Duplicate username in batch: " + trimmedUsername);
            }
            String rawFullName = (entry.length >= 2) ? entry[1] : null;
            String trimmedFullName = (rawFullName == null || rawFullName.isBlank())
                    ? trimmedUsername
                    : rawFullName.trim();
            String rawPassword = generateRandomPassword(BATCH_PASSWORD_LENGTH);
            String passwordHash = BCrypt.hashpw(rawPassword, BCrypt.gensalt(10));
            prepared.add(new PreparedEntry(trimmedUsername, trimmedFullName, rawPassword, passwordHash));
        }

        List<BatchCreatedContestant> created = new ArrayList<>(prepared.size());

        if (NeonDataSourceConfig.isMockMode()) {
            synchronized (MOCK_LOCK) {
                for (PreparedEntry entry : prepared) {
                    if (MOCK_STORE_BY_USERNAME.containsKey(entry.username())) {
                        throw new IllegalStateException("Contestant username already exists: " + entry.username());
                    }
                }
                Instant now = Instant.now();
                for (PreparedEntry entry : prepared) {
                    int id = MOCK_ID_GEN.incrementAndGet();
                    MockContestant mock = new MockContestant(
                            id, entry.username(), entry.passwordHash(), entry.fullName(), false, now
                    );
                    MOCK_STORE_BY_USERNAME.put(entry.username(), mock);
                    MOCK_STORE_BY_ID.put(id, mock);
                    ContestantDTO dto = new ContestantDTO(id, entry.username(), entry.fullName(), false, now);
                    created.add(new BatchCreatedContestant(dto, entry.rawPassword()));
                }
                return created;
            }
        }

        String sql = "INSERT INTO contestants (username, password_hash, full_name, is_locked) " +
                     "VALUES (?, ?, ?, FALSE) RETURNING id, created_at";
        try (Connection conn = NeonDataSourceConfig.getConnection()) {
            boolean previousAutoCommit = conn.getAutoCommit();
            conn.setAutoCommit(false);
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                for (PreparedEntry entry : prepared) {
                    ps.setString(1, entry.username());
                    ps.setString(2, entry.passwordHash());
                    ps.setString(3, entry.fullName());
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new SQLException("Failed to insert contestant: " + entry.username());
                        }
                        int id = rs.getInt("id");
                        Timestamp ts = rs.getTimestamp("created_at");
                        Instant createdAt = (ts != null) ? ts.toInstant() : Instant.now();
                        ContestantDTO dto = new ContestantDTO(
                                id, entry.username(), entry.fullName(), false, createdAt
                        );
                        created.add(new BatchCreatedContestant(dto, entry.rawPassword()));
                    }
                }
                conn.commit();
                return created;
            } catch (SQLException ex) {
                try {
                    conn.rollback();
                } catch (SQLException rollbackEx) {
                    logger.error("Failed to rollback batch contestant creation: {}", rollbackEx.getMessage());
                }
                if ("23505".equals(ex.getSQLState())) {
                    throw new IllegalStateException("Duplicate contestant username in batch creation", ex);
                }
                throw ex;
            } catch (Exception ex) {
                try {
                    conn.rollback();
                } catch (SQLException rollbackEx) {
                    logger.error("Failed to rollback batch contestant creation: {}", rollbackEx.getMessage());
                }
                throw ex;
            } finally {
                try {
                    conn.setAutoCommit(previousAutoCommit);
                } catch (SQLException autoCommitEx) {
                    logger.debug("Could not restore autoCommit: {}", autoCommitEx.getMessage());
                }
            }
        }
    }

    private static String generateRandomPassword(int length) {
        StringBuilder sb = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            int idx = SECURE_RANDOM.nextInt(PASSWORD_ALPHABET.length());
            sb.append(PASSWORD_ALPHABET.charAt(idx));
        }
        return sb.toString();
    }

    /**
     * Lists all registered contestant accounts.
     */
    public List<ContestantDTO> getAllContestants() {
        List<ContestantDTO> list = new ArrayList<>();

        if (NeonDataSourceConfig.isMockMode()) {
            for (MockContestant m : MOCK_STORE_BY_ID.values()) {
                list.add(new ContestantDTO(m.id, m.username, m.fullName, m.isLocked, m.createdAt));
            }
            list.sort(java.util.Comparator.comparingInt(ContestantDTO::getId));
            return list;
        }

        String sql = "SELECT id, username, full_name, is_locked, created_at FROM contestants ORDER BY id ASC";
        try (Connection conn = NeonDataSourceConfig.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                Timestamp ts = rs.getTimestamp("created_at");
                Instant created = (ts != null) ? ts.toInstant() : Instant.now();
                list.add(new ContestantDTO(
                        rs.getInt("id"),
                        rs.getString("username"),
                        rs.getString("full_name"),
                        rs.getBoolean("is_locked"),
                        created
                ));
            }
        } catch (SQLException e) {
            logger.error("Error loading contestants from DB: {}", e.getMessage());
        }
        return list;
    }

    /**
     * Locks or unlocks a contestant account.
     */
    public boolean setLockStatus(int contestantId, boolean locked) {
        if (contestantId <= 0) {
            return false;
        }
        if (NeonDataSourceConfig.isMockMode()) {
            MockContestant mock = MOCK_STORE_BY_ID.get(contestantId);
            if (mock != null) {
                mock.isLocked = locked;
                return true;
            }
            return false;
        }

        String sql = "UPDATE contestants SET is_locked = ? WHERE id = ?";
        try (Connection conn = NeonDataSourceConfig.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setBoolean(1, locked);
            ps.setInt(2, contestantId);
            return ps.executeUpdate() > 0;
        } catch (SQLException e) {
            logger.error("Failed to update lock status for contestant {}: {}", contestantId, e.getMessage());
            return false;
        }
    }

    public ContestantDTO getById(int contestantId) {
        if (contestantId <= 0) {
            return null;
        }
        if (NeonDataSourceConfig.isMockMode()) {
            MockContestant mock = MOCK_STORE_BY_ID.get(contestantId);
            if (mock != null) {
                return new ContestantDTO(mock.id, mock.username, mock.fullName, mock.isLocked, mock.createdAt);
            }
            return null;
        }

        String sql = "SELECT id, username, full_name, is_locked, created_at FROM contestants WHERE id = ?";
        try (Connection conn = NeonDataSourceConfig.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, contestantId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    Timestamp ts = rs.getTimestamp("created_at");
                    Instant created = (ts != null) ? ts.toInstant() : Instant.now();
                    return new ContestantDTO(
                            rs.getInt("id"),
                            rs.getString("username"),
                            rs.getString("full_name"),
                            rs.getBoolean("is_locked"),
                            created
                    );
                }
            }
        } catch (SQLException e) {
            logger.error("Error retrieving contestant by id {}: {}", contestantId, e.getMessage());
        }
        return null;
    }

    private static class MockContestant {
        final int id;
        final String username;
        volatile String passwordHash;
        final String fullName;
        volatile boolean isLocked;
        final Instant createdAt;

        MockContestant(int id, String username, String passwordHash, String fullName, boolean isLocked, Instant createdAt) {
            this.id = id;
            this.username = username;
            this.passwordHash = passwordHash;
            this.fullName = fullName;
            this.isLocked = isLocked;
            this.createdAt = createdAt;
        }
    }
}
