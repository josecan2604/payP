package com.arana.payout.persistence;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;

public interface LedgerAccountJpaRepository extends JpaRepository<LedgerAccountEntity, String> {

    /** Create the account if it does not exist yet; a concurrent creator never causes a duplicate-key error. */
    @Modifying
    @Query(value = "insert into ledger_account (id, type, currency, created_at) " +
                   "values (:id, :type, :currency, :now) on conflict do nothing", nativeQuery = true)
    int insertIfAbsent(@Param("id") String id, @Param("type") String type,
                       @Param("currency") String currency, @Param("now") Instant now);
}
