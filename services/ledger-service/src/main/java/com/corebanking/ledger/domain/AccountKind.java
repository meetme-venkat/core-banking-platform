package com.corebanking.ledger.domain;

/** CUSTOMER balances may never go below zero; INTERNAL (settlement, suspense, funding) accounts may. */
public enum AccountKind {
    CUSTOMER, INTERNAL
}
