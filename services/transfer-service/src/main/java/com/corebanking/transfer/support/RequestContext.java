package com.corebanking.transfer.support;

import org.slf4j.MDC;

/** Correlation data for the current request, carried in the MDC so logs and events share it. */
public final class RequestContext {

    public static final String CORRELATION_ID = "correlationId";
    public static final String REQUEST_ID = "requestId";
    public static final String OPERATION = "operation";
    public static final String ERROR_CODE = "errorCode";

    private RequestContext() {
    }

    public static String correlationId() {
        String v = MDC.get(CORRELATION_ID);
        return v == null ? "no-correlation" : v;
    }

    public static String requestId() {
        String v = MDC.get(REQUEST_ID);
        return v == null ? correlationId() : v;
    }

    public static void operation(String name) {
        MDC.put(OPERATION, name);
    }
}
