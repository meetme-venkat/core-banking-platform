package com.corebanking.transfer.application;

/** Reads the current W3C trace context for the event envelope. */
public interface TraceContext {
    String traceparent();
}
