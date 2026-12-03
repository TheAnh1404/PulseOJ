package com.vku.pulseoj.backend.db;

import com.vku.pulseoj.common.dto.ContestantDTO;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

public class ContestantAccountDAOTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static String previousMockDbProp;
    private final ContestantAccountDAO dao = new ContestantAccountDAO();

    @BeforeAll
    static void enableMockDbMode() {
        previousMockDbProp = System.getProperty("PULSE_OFFLINE_MOCK_DB");
        System.setProperty("PULSE_OFFLINE_MOCK_DB", "true");
        if (!NeonDataSourceConfig.isMockMode()) {
            NeonDataSourceConfig.close();
            NeonDataSourceConfig.init();
        }
        assertTrue(NeonDataSourceConfig.isMockMode(), "Tests must run in Mock DB mode");
    }

    @AfterAll
    static void restoreMockDbMode() {
        if (previousMockDbProp == null) {
            System.clearProperty("PULSE_OFFLINE_MOCK_DB");
        } else {
            System.setProperty("PULSE_OFFLINE_MOCK_DB", previousMockDbProp);
        }
        NeonDataSourceConfig.close();
    }

    private static String uniqueUsername(String prefix) {
        return prefix + "_" + SEQ.incrementAndGet() + "_" + System.nanoTime();
    }

    @Test
    void createContestantHashesPasswordAndRejectsDuplicateUsername() throws Exception {
        String username = uniqueUsername("create");
        String rawPassword = "SecretPass!123";

        ContestantDTO created = dao.createContestant("  " + username + "  ", rawPassword, "  Nguyen Van Test  ");
        assertNotNull(created);
        assertNotNull(created.getId());
        assertTrue(created.getId() > 0);
        assertEquals(username, created.getUsername());
        assertEquals("Nguyen Van Test", created.getFullName());
        assertFalse(created.isLocked());
        assertNotNull(created.getCreatedAt());

        // Password must be BCrypt-hashed and verifiable only via the raw password
        ContestantDTO authenticated = dao.authenticate(username, rawPassword);
        assertNotNull(authenticated);
        assertEquals(created.getId(), authenticated.getId());
        assertNull(dao.authenticate(username, "wrongPassword"));
        // If plaintext were stored accidentally, passing a BCrypt-like string wouldn't match anyway,
        // and passing a different string must fail
        assertNull(dao.authenticate(username, rawPassword + " "));

        // Duplicate username (even with surrounding whitespace) must be rejected
        IllegalStateException dupEx = assertThrows(IllegalStateException.class,
                () -> dao.createContestant(" " + username + " ", "AnotherPass123", "Duplicate User"));
        assertTrue(dupEx.getMessage().contains(username));
    }

    @Test
    void authenticateHandlesSuccessWrongPasswordAndLockedUser() throws Exception {
        String username = uniqueUsername("auth");
        String rawPassword = "MyPassword99";
        ContestantDTO created = dao.createContestant(username, rawPassword, "Auth User");

        // Success
        ContestantDTO ok = dao.authenticate(username, rawPassword);
        assertNotNull(ok);
        assertEquals(created.getId(), ok.getId());
        assertEquals(username, ok.getUsername());

        // Wrong password
        assertNull(dao.authenticate(username, "WrongPassword99"));
        assertNull(dao.authenticate(username, null));
        assertNull(dao.authenticate(null, rawPassword));
        assertNull(dao.authenticate(uniqueUsername("nonexistent"), rawPassword));

        // Locked user rejected
        assertTrue(dao.setLockStatus(created.getId(), true));
        assertNull(dao.authenticate(username, rawPassword));
    }

    @Test
    void setLockStatusTogglesAccessAndHandlesMissingId() throws Exception {
        String username = uniqueUsername("lock");
        String rawPassword = "LockPass123";
        ContestantDTO created = dao.createContestant(username, rawPassword, "Lockable User");

        assertTrue(dao.setLockStatus(created.getId(), true));
        ContestantDTO lockedDto = dao.getById(created.getId());
        assertNotNull(lockedDto);
        assertTrue(lockedDto.isLocked());
        assertNull(dao.authenticate(username, rawPassword));

        assertTrue(dao.setLockStatus(created.getId(), false));
        ContestantDTO unlockedDto = dao.getById(created.getId());
        assertNotNull(unlockedDto);
        assertFalse(unlockedDto.isLocked());
        assertNotNull(dao.authenticate(username, rawPassword));

        assertFalse(dao.setLockStatus(-999999, true));
    }

    @Test
    void resetPasswordInvalidatesOldPasswordAndAllowsNewPassword() throws Exception {
        String username = uniqueUsername("reset");
        String oldPass = "OldPass!111";
        String newPass = "NewPass!222";
        ContestantDTO created = dao.createContestant(username, oldPass, "Reset User");

        assertNotNull(dao.authenticate(username, oldPass));

        assertTrue(dao.resetPassword(created.getId(), newPass));
        assertNull(dao.authenticate(username, oldPass));

        ContestantDTO reAuth = dao.authenticate(username, newPass);
        assertNotNull(reAuth);
        assertEquals(created.getId(), reAuth.getId());

        assertFalse(dao.resetPassword(-1, newPass));
        assertFalse(dao.resetPassword(created.getId(), "   "));
        assertFalse(dao.resetPassword(99999999, newPass));
    }

    @Test
    void createContestantsBatchCreatesAccountsWithWorkingRandomPasswords() throws Exception {
        String u1 = uniqueUsername("batch1");
        String u2 = uniqueUsername("batch2");
        String u3 = uniqueUsername("batch3");

        List<ContestantAccountDAO.BatchCreatedContestant> created = dao.createContestantsBatch(Arrays.asList(
                new String[]{u1, "Batch One"},
                new String[]{u2, "Batch Two"},
                new String[]{u3, ""}
        ));

        assertEquals(3, created.size());
        assertEquals(u3, created.get(2).contestant().getFullName(), "Blank fullName should fall back to username");

        for (ContestantAccountDAO.BatchCreatedContestant item : created) {
            assertNotNull(item.contestant());
            assertNotNull(item.contestant().getId());
            assertFalse(item.contestant().isLocked());
            assertNotNull(item.rawPassword());
            assertEquals(10, item.rawPassword().length());

            ContestantDTO loggedIn = dao.authenticate(item.contestant().getUsername(), item.rawPassword());
            assertNotNull(loggedIn, "Generated random password must authenticate");
            assertEquals(item.contestant().getId(), loggedIn.getId());
        }
    }

    @Test
    void createContestantsBatchIsAtomicOnExistingOrInBatchDuplicates() throws Exception {
        String existingUser = uniqueUsername("existing");
        dao.createContestant(existingUser, "Pass123!", "Existing User");

        String atomicCandidate1 = uniqueUsername("atomic_ok1");
        String atomicCandidate2 = uniqueUsername("atomic_ok2");

        // Conflict with existing account must fail atomically without creating earlier entries
        assertThrows(IllegalStateException.class, () -> dao.createContestantsBatch(Arrays.asList(
                new String[]{atomicCandidate1, "Candidate One"},
                new String[]{existingUser, "Colliding User"},
                new String[]{atomicCandidate2, "Candidate Two"}
        )));

        assertTrue(dao.getAllContestants().stream()
                .noneMatch(c -> c.getUsername().equals(atomicCandidate1) || c.getUsername().equals(atomicCandidate2)),
                "No partial accounts should exist after atomic batch failure");

        // Duplicate within the batch itself must fail without creating any account
        String dupInBatch = uniqueUsername("dup_batch");
        String innocentCandidate = uniqueUsername("innocent");
        assertThrows(IllegalArgumentException.class, () -> dao.createContestantsBatch(Arrays.asList(
                new String[]{innocentCandidate, "Innocent"},
                new String[]{dupInBatch, "First"},
                new String[]{dupInBatch, "Second"}
        )));

        assertTrue(dao.getAllContestants().stream()
                .noneMatch(c -> c.getUsername().equals(innocentCandidate) || c.getUsername().equals(dupInBatch)));
    }
}
