package com.arana.payout.ledger;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Spiky traffic against the balance snapshot. Runs on its own in-memory DB (with a generous
 * lock timeout, since writers to one row are expected to queue on its lock).
 */
@SpringBootTest
@TestPropertySource(properties =
        "spring.datasource.url=jdbc:h2:mem:concurrency;MODE=PostgreSQL;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000")
class LedgerConcurrencyTest {

    private static final int THREADS = 20;

    @Autowired LedgerService ledger;

    @Test
    void parallelDebits_neverOverdrawClientFunds() throws Exception {
        String account = LedgerAccounts.clientFunds("race-client");
        ledger.post("FUNDING", "seed:race", List.of(
                JournalLine.debit(LedgerAccounts.BANK_CASH, AccountType.ASSET, new BigDecimal("100.00"), "USD"),
                JournalLine.credit(account, AccountType.LIABILITY, new BigDecimal("100.00"), "USD")));

        // 20 payouts of 10.00 race for a 100.00 balance: exactly 10 may succeed.
        List<Outcome> outcomes = runConcurrently(i -> () -> {
            try {
                ledger.post("PAYOUT_COMMIT", "race-" + i, List.of(
                        JournalLine.debit(account, AccountType.LIABILITY, new BigDecimal("10.00"), "USD"),
                        JournalLine.credit(LedgerAccounts.PAYOUTS_IN_TRANSIT, AccountType.LIABILITY,
                                new BigDecimal("10.00"), "USD")));
                return Outcome.OK;
            } catch (InsufficientFundsException e) {
                return Outcome.INSUFFICIENT;
            }
        });

        assertThat(outcomes).filteredOn(o -> o == Outcome.OK).hasSize(10);
        assertThat(outcomes).filteredOn(o -> o == Outcome.INSUFFICIENT).hasSize(10);
        assertThat(ledger.snapshotBalance(account)).isEqualByComparingTo("0.00");
        // Rejected postings rolled back their journal lines too: journal and snapshot agree.
        assertThat(ledger.availableBalance(account)).isEqualByComparingTo("0.00");
        assertThat(ledger.reconcileAll()).allMatch(ReconItem::matches);
    }

    @Test
    void parallelFirstPostings_toANewAccount_allSucceed() throws Exception {
        String account = LedgerAccounts.clientFunds("brand-new-client");

        // Every thread is the "first" posting to an account with no rows yet.
        List<Outcome> outcomes = runConcurrently(i -> () -> {
            ledger.post("FUNDING", "seed:new-" + i, List.of(
                    JournalLine.debit(LedgerAccounts.BANK_CASH, AccountType.ASSET, new BigDecimal("5.00"), "USD"),
                    JournalLine.credit(account, AccountType.LIABILITY, new BigDecimal("5.00"), "USD")));
            return Outcome.OK;
        });

        assertThat(outcomes).containsOnly(Outcome.OK).hasSize(THREADS);
        assertThat(ledger.snapshotBalance(account)).isEqualByComparingTo("100.00");
        assertThat(ledger.reconcileAll()).allMatch(ReconItem::matches);
    }

    private enum Outcome { OK, INSUFFICIENT }

    private interface Task {
        Callable<Outcome> forIndex(int i);
    }

    /** Release all tasks at once (a spike) and collect their outcomes; unexpected errors fail the test. */
    private List<Outcome> runConcurrently(Task task) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(THREADS);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<Outcome>> futures = new ArrayList<>();
            for (int i = 0; i < THREADS; i++) {
                Callable<Outcome> c = task.forIndex(i);
                futures.add(pool.submit(() -> {
                    start.await();
                    return c.call();
                }));
            }
            start.countDown();
            List<Outcome> results = new ArrayList<>();
            for (Future<Outcome> f : futures) {
                results.add(f.get());
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }
}
