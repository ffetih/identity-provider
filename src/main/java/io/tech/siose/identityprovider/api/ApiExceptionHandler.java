package io.tech.siose.identityprovider.api;

import io.tech.siose.identityprovider.shared.DomainValidationException;
import io.tech.siose.identityprovider.shared.ForbiddenOperationException;
import io.tech.siose.identityprovider.shared.ResourceConflictException;
import io.tech.siose.identityprovider.shared.ResourceNotFoundException;
import io.tech.siose.identityprovider.tenant.IdentityBackendException;
import io.tech.siose.identityprovider.tenant.IdentityBackendUnavailableException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;
import java.net.URI;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

@RestControllerAdvice
class ApiExceptionHandler extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(
            MethodArgumentNotValidException ex, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        List<FieldValidationError> errors = ex.getBindingResult().getFieldErrors().stream()
                .map(error -> new FieldValidationError(
                        error.getField(),
                        error.getDefaultMessage() == null ? "invalid value" : error.getDefaultMessage()))
                .sorted(Comparator.comparing(FieldValidationError::field))
                .toList();

        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Request validation failed.");
        problem.setType(ProblemTypes.VALIDATION_FAILED);
        problem.setTitle("Validation Failed");
        if (request instanceof ServletWebRequest servletWebRequest) {
            problem.setInstance(URI.create(servletWebRequest.getRequest().getRequestURI()));
        }
        problem.setProperty("errors", errors);

        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .headers(headers)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(problem);
    }

    @ExceptionHandler(ConstraintViolationException.class)
    ProblemDetail handleConstraintViolation(ConstraintViolationException ex, HttpServletRequest request) {
        List<FieldValidationError> errors = ex.getConstraintViolations().stream()
                .map(violation -> new FieldValidationError(
                        lastPathSegment(violation.getPropertyPath().toString()), violation.getMessage()))
                .sorted(Comparator.comparing(FieldValidationError::field))
                .toList();

        ProblemDetail problem = problem(
                HttpStatus.BAD_REQUEST,
                ProblemTypes.VALIDATION_FAILED,
                "Validation Failed",
                "Request validation failed.",
                request);
        problem.setProperty("errors", errors);
        return problem;
    }

    @ExceptionHandler(DomainValidationException.class)
    ProblemDetail handleDomainValidation(DomainValidationException ex, HttpServletRequest request) {
        ProblemDetail problem = problem(
                HttpStatus.BAD_REQUEST,
                ProblemTypes.VALIDATION_FAILED,
                "Validation Failed",
                "Request validation failed.",
                request);
        problem.setProperty("errors", List.of(new FieldValidationError(ex.field(), ex.getMessage())));
        return problem;
    }

    @ExceptionHandler(ResourceNotFoundException.class)
    ProblemDetail handleResourceNotFound(ResourceNotFoundException ex, HttpServletRequest request) {
        return problem(HttpStatus.NOT_FOUND, ProblemTypes.of(ex.code()), ex.title(), ex.getMessage(), request);
    }

    @ExceptionHandler(ResourceConflictException.class)
    ProblemDetail handleResourceConflict(ResourceConflictException ex, HttpServletRequest request) {
        return problem(HttpStatus.CONFLICT, ProblemTypes.of(ex.code()), ex.title(), ex.getMessage(), request);
    }

    @ExceptionHandler(ForbiddenOperationException.class)
    ProblemDetail handleForbiddenOperation(ForbiddenOperationException ex, HttpServletRequest request) {
        return problem(HttpStatus.FORBIDDEN, ProblemTypes.of(ex.code()), ex.title(), ex.getMessage(), request);
    }

    // Never expose underlying identity engine URLs, paths, or error bodies to clients (invariant I11).
    @ExceptionHandler(IdentityBackendUnavailableException.class)
    ResponseEntity<ProblemDetail> handleIdentityBackendUnavailable(
            IdentityBackendUnavailableException ex, HttpServletRequest request) {
        String correlationId = UUID.randomUUID().toString();
        log.error("Identity backend unavailable (correlationId={}): {}", correlationId, ex.getMessage(), ex);

        ProblemDetail problem = problem(
                HttpStatus.SERVICE_UNAVAILABLE,
                ProblemTypes.IDENTITY_BACKEND_UNAVAILABLE,
                "Identity Engine Unavailable",
                "The identity engine is temporarily unavailable. Retry later.",
                request);
        problem.setProperty("correlationId", correlationId);
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .header(HttpHeaders.RETRY_AFTER, ProblemTypes.RETRY_AFTER_SECONDS)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(problem);
    }

    @ExceptionHandler(IdentityBackendException.class)
    ProblemDetail handleIdentityBackendError(IdentityBackendException ex, HttpServletRequest request) {
        String correlationId = UUID.randomUUID().toString();
        log.error("Identity backend error (correlationId={}): {}", correlationId, ex.getMessage(), ex);

        ProblemDetail problem = problem(
                HttpStatus.BAD_GATEWAY,
                ProblemTypes.IDENTITY_BACKEND_ERROR,
                "Identity Engine Error",
                "The identity engine did not respond as expected.",
                request);
        problem.setProperty("correlationId", correlationId);
        return problem;
    }

    @ExceptionHandler(Exception.class)
    ProblemDetail handleUnexpected(Exception ex, HttpServletRequest request) throws Exception {
        if (ex instanceof AccessDeniedException || ex instanceof AuthenticationException) {
            throw ex;
        }
        String correlationId = UUID.randomUUID().toString();
        log.error("Unexpected error (correlationId={})", correlationId, ex);

        ProblemDetail problem = problem(
                HttpStatus.INTERNAL_SERVER_ERROR,
                ProblemTypes.INTERNAL_ERROR,
                "Internal Server Error",
                "An unexpected error occurred.",
                request);
        problem.setProperty("correlationId", correlationId);
        return problem;
    }

    private static ProblemDetail problem(
            HttpStatus status, URI type, String title, String detail, HttpServletRequest request) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setType(type);
        problem.setTitle(title);
        problem.setInstance(URI.create(request.getRequestURI()));
        return problem;
    }

    private static String lastPathSegment(String path) {
        int lastDot = path.lastIndexOf('.');
        return lastDot >= 0 ? path.substring(lastDot + 1) : path;
    }

    record FieldValidationError(String field, String message) {}
}
