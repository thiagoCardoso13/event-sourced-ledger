package com.thiago.ledger.api;

import com.thiago.ledger.domain.Rejection;
import com.thiago.ledger.eventstore.ConcurrencyConflict;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class ErrorHandler {

    @ExceptionHandler(Rejection.class)
    ProblemDetail rejected(Rejection e) {
        HttpStatus status = switch (e.reason()) {
            case INVALID -> HttpStatus.BAD_REQUEST;
            case NOT_FOUND -> HttpStatus.NOT_FOUND;
            case ALREADY_EXISTS -> HttpStatus.CONFLICT;
            case NOT_ALLOWED, KEY_REUSED -> HttpStatus.UNPROCESSABLE_CONTENT;
        };
        return ProblemDetail.forStatusAndDetail(status, e.getMessage());
    }

    @ExceptionHandler(ConcurrencyConflict.class)
    ProblemDetail conflict(ConcurrencyConflict e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, "too much contention, try again");
    }
}
