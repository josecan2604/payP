package com.arana.payout.persistence;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.Instant;

public interface AccountBalanceJpaRepository extends JpaRepository<AccountBalanceEntity, String> {

    /**
     * Create the account's snapshot row at zero if it does not exist yet. Safe under
     * concurrency: two first postings racing here never raise a duplicate-key error.
     */
    @Modifying
    @Query(value = "insert into account_balance (account_id, balance, updated_at) " +
                   "values (:id, 0, :now) on conflict do nothing", nativeQuery = true)
    int insertIfAbsent(@Param("id") String id, @Param("now") Instant now);

    /**
     * Atomically add a delta to an account's cached balance (no guard). The single UPDATE
     * takes the row lock, so concurrent postings to the same account queue up and none is lost.
     */
    @Modifying
    @Query("update AccountBalanceEntity b set b.balance = b.balance + :delta, b.updatedAt = :now " +
           "where b.accountId = :id")
    int addToBalance(@Param("id") String id, @Param("delta") BigDecimal delta, @Param("now") Instant now);

    /**
     * Conditional update: apply the delta only if the balance stays >= 0. The funds check and
     * the debit are one statement under the row lock, so two concurrent payouts can never both
     * spend the same money. Returns 0 when funds are insufficient.
     */
    @Modifying
    @Query("update AccountBalanceEntity b set b.balance = b.balance + :delta, b.updatedAt = :now " +
           "where b.accountId = :id and b.balance + :delta >= 0")
    int addToBalanceIfSufficient(@Param("id") String id, @Param("delta") BigDecimal delta,
                                 @Param("now") Instant now);
}
