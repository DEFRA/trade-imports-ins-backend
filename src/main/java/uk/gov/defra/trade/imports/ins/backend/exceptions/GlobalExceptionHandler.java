package uk.gov.defra.trade.imports.ins.backend.exceptions;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import uk.gov.defra.trade.imports.ins.backend.logging.ExceptionWithoutInput;
import uk.gov.defra.trade.imports.ins.backend.support.ProblemDetailsFactory;

import java.net.URI;
import java.util.HashMap;
import java.util.Map;

/**
 * Turns application exceptions into RFC 7807 {@link ProblemDetail} responses that carry the
 * request's trace id, and logs each one.
 */
@RestControllerAdvice
@Slf4j
public class GlobalExceptionHandler {

  private static final URI TYPE_VALIDATION_ERROR =
      URI.create("https://api.cdp.defra.cloud/problems/validation-error");
  private static final URI TYPE_NOT_FOUND =
      URI.create("https://api.cdp.defra.cloud/problems/not-found");
  private static final URI TYPE_CONFLICT =
      URI.create("https://api.cdp.defra.cloud/problems/conflict");
  private static final URI TYPE_INTERNAL_ERROR =
      URI.create("https://api.cdp.defra.cloud/problems/internal-error");
  private static final String VALIDATION_DETAIL = "Validation failed for one or more fields";

  /**
   * Handle validation errors (400 Bad Request).
   */
  @ExceptionHandler(MethodArgumentNotValidException.class)
  public ProblemDetail handleValidationException(MethodArgumentNotValidException ex) {
    log.atWarn().setCause(ExceptionWithoutInput.standingInFor(ex)).log("Validation error");

    ProblemDetail problemDetail = ProblemDetailsFactory.problemDetail(
        HttpStatus.BAD_REQUEST, TYPE_VALIDATION_ERROR, "Validation Error", VALIDATION_DETAIL);

    Map<String, String> errors = new HashMap<>();
    for (FieldError error : ex.getBindingResult().getFieldErrors()) {
      errors.put(error.getField(), error.getDefaultMessage());
    }
    problemDetail.setProperty("errors", errors);

    return problemDetail;
  }

  /**
   * Handle method-parameter validation errors from {@code @Validated} controllers (400 Bad Request).
   */
  @ExceptionHandler(ConstraintViolationException.class)
  public ProblemDetail handleConstraintViolationException(ConstraintViolationException ex) {
    log.atWarn().setCause(ex).log("Constraint violation");

    ProblemDetail problemDetail = ProblemDetailsFactory.problemDetail(
        HttpStatus.BAD_REQUEST, TYPE_VALIDATION_ERROR, "Validation Error", VALIDATION_DETAIL);

    Map<String, String> errors = new HashMap<>();
    for (ConstraintViolation<?> violation : ex.getConstraintViolations()) {
      errors.put(lastPathSegment(violation), violation.getMessage());
    }
    problemDetail.setProperty("errors", errors);

    return problemDetail;
  }

  private static String lastPathSegment(ConstraintViolation<?> violation) {
    String propertyPath = violation.getPropertyPath().toString();
    return propertyPath.contains(".")
        ? propertyPath.substring(propertyPath.lastIndexOf('.') + 1)
        : propertyPath;
  }

  /**
   * Handle not found errors (404 Not Found).
   */
  @ExceptionHandler(NotFoundException.class)
  public ProblemDetail handleNotFoundException(NotFoundException ex) {
    log.atWarn().setCause(ex).log("Resource not found");

    return ProblemDetailsFactory.problemDetail(
        HttpStatus.NOT_FOUND, TYPE_NOT_FOUND, "Resource Not Found", ex.getMessage());
  }

  /**
   * Handle conflict errors (409 Conflict).
   */
  @ExceptionHandler(ConflictException.class)
  public ProblemDetail handleConflictException(ConflictException ex) {
    log.atWarn().setCause(ex).log("Resource conflict");

    return ProblemDetailsFactory.problemDetail(
        HttpStatus.CONFLICT, TYPE_CONFLICT, "Resource Conflict", ex.getMessage());
  }

  /**
   * Handle unexpected runtime errors (500 Internal Server Error).
   */
  @ExceptionHandler({
      RuntimeException.class,
      IllegalStateException.class,
      IllegalArgumentException.class
  })
  public ProblemDetail handleException(Exception ex) {
    log.atError().setCause(ex).log("Unexpected error");

    return ProblemDetailsFactory.problemDetail(
        HttpStatus.INTERNAL_SERVER_ERROR,
        TYPE_INTERNAL_ERROR,
        "Internal Server Error",
        "An unexpected error occurred. Please try again later.");
  }
}
