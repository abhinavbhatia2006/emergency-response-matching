package org.sahara;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.bind.MethodArgumentNotValidException;

class Failure extends RuntimeException {
    final int status;

    Failure(int status, String message) {
        super(message);
        this.status = status;
    }

    static Failure conflict() {
        return new Failure(409, "This record changed. Refresh and check its current state.");
    }

    static Failure missing() {
        return new Failure(404, "Record not found.");
    }
}

@RestControllerAdvice
class Errors {
    @ExceptionHandler({org.springframework.dao.DataAccessResourceFailureException.class,
        org.springframework.dao.TransientDataAccessException.class,
        org.springframework.transaction.CannotCreateTransactionException.class})
    org.springframework.http.ResponseEntity<ProblemDetail> unavailable() {
        return org.springframework.http.ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
            .header("Retry-After","3")
            .body(ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE,
                "Service temporarily unavailable. Check the record before retrying a change."));
    }

    @ExceptionHandler(Failure.class)
    ProblemDetail handle(Failure ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.valueOf(ex.status), ex.getMessage());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ProblemDetail invalid(MethodArgumentNotValidException ex) {
        var error = ex.getBindingResult().getFieldError();
        String message = error == null ? "Invalid input." : error.getField() + " " + error.getDefaultMessage();
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, message);
    }
}
