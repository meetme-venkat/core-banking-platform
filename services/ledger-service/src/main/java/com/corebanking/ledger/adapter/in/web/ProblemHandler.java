package com.corebanking.ledger.adapter.in.web;

import com.corebanking.ledger.domain.DomainException;
import com.corebanking.ledger.domain.ErrorCode;
import com.corebanking.ledger.support.RequestContext;
import java.net.URI;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authorization.AuthorizationDeniedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/** RFC 9457 problem details with a stable errorCode and the correlationId (ADR-008). No internals leak. */
@RestControllerAdvice
class ProblemHandler {

    private static final Logger log = LoggerFactory.getLogger(ProblemHandler.class);

    @ExceptionHandler(DomainException.class)
    ResponseEntity<ProblemDetail> domain(DomainException e) {
        return problem(e.code(), e.getMessage());
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class,
            MethodArgumentTypeMismatchException.class})
    ResponseEntity<ProblemDetail> invalid(Exception e) {
        return problem(ErrorCode.REQUEST_INVALID, "Request body or parameters are not valid");
    }

    @ExceptionHandler({AccessDeniedException.class, AuthorizationDeniedException.class})
    ResponseEntity<ProblemDetail> denied(Exception e) {
        return problem(ErrorCode.ACCESS_DENIED, "Missing permission for this operation");
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    ResponseEntity<ProblemDetail> integrity(DataIntegrityViolationException e) {
        if (String.valueOf(e.getMessage()).contains("uq_postings_reverses")) {
            return problem(ErrorCode.POSTING_ALREADY_REVERSED, "Posting was already reversed");
        }
        if (String.valueOf(e.getMessage()).contains("ledger_posting_unbalanced")
                || String.valueOf(e.getMessage()).contains("ck_customer_not_negative")) {
            // the database trigger caught an unbalanced posting the code should have rejected: a bug, alert on it
            log.error("Database refused an unbalanced posting errorCode=LEDGER_INVARIANT_VIOLATION");
            return problem(ErrorCode.LEDGER_INVARIANT_VIOLATION, "Posting refused by ledger invariant");
        }
        log.error("Integrity violation errorCode=INTERNAL_ERROR", e);
        return problem(ErrorCode.INTERNAL_ERROR, "Unexpected error");
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ProblemDetail> unexpected(Exception e) {
        log.error("Unhandled error errorCode=INTERNAL_ERROR", e);
        return problem(ErrorCode.INTERNAL_ERROR, "Unexpected error");
    }

    static ResponseEntity<ProblemDetail> problem(ErrorCode code, String detail) {
        MDC.put(RequestContext.ERROR_CODE, code.name());
        if (code.httpStatus() < 500) {
            log.info("Request rejected errorCode={} status={}", code, code.httpStatus());
        }
        ProblemDetail p = ProblemDetail.forStatusAndDetail(HttpStatus.valueOf(code.httpStatus()), detail);
        p.setType(URI.create("https://errors.core-banking.example/" + code.name().toLowerCase().replace('_', '-')));
        p.setTitle(code.title());
        p.setProperty("errorCode", code.name());
        p.setProperty("correlationId", RequestContext.correlationId());
        return ResponseEntity.status(code.httpStatus()).body(p);
    }
}
