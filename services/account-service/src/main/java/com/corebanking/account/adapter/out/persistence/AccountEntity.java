package com.corebanking.account.adapter.out.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "accounts")
class AccountEntity {

    @Id
    UUID id;

    @Column(name = "account_number", nullable = false, updatable = false, length = 12)
    String accountNumber;

    @Column(name = "party_id", nullable = false, updatable = false)
    UUID partyId;

    @Column(name = "account_type", nullable = false, updatable = false, length = 16)
    String accountType;

    @Column(nullable = false, updatable = false, length = 3)
    String currency;

    @Column(nullable = false, length = 24)
    String status;

    @Version
    long version;

    @Column(name = "created_at", nullable = false, updatable = false)
    Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    Instant updatedAt;

    @Column(name = "closed_at")
    Instant closedAt;
}
