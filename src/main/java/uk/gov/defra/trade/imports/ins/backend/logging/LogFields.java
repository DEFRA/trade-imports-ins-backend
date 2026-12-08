package uk.gov.defra.trade.imports.ins.backend.logging;

import org.slf4j.spi.LoggingEventBuilder;

/**
 * The keys of the key-value pairs a log line carries its context in, each a field CDP keeps.
 */
public final class LogFields {

  public static final String EVENT_REFERENCE = "event.reference";
  public static final String EVENT_REASON = "event.reason";
  public static final String TENANT_ID = "tenant.id";
  public static final String TENANT_MESSAGE = "tenant.message";
  public static final String HTTP_REQUEST_METHOD = "http.request.method";
  public static final String URL_PATH = "url.path";
  public static final String TRACE_ID = "trace.id";
  public static final String EVENT_CATEGORY = "event.category";
  public static final String EVENT_ACTION = "event.action";
  public static final String EVENT_OUTCOME = "event.outcome";
  public static final String EVENT_DURATION = "event.duration";

  private LogFields() {}

  /** Adds the notification reference to the line, unless the reference is null. */
  public static LoggingEventBuilder withReference(LoggingEventBuilder line, String reference) {
    return reference == null ? line : line.addKeyValue(EVENT_REFERENCE, reference);
  }

  /**
   * Adds the text {@link NamedValuesText#of} wrote to the line as its tenant message, unless the
   * text is null.
   */
  public static LoggingEventBuilder withTenantMessage(
      LoggingEventBuilder line, String tenantMessage) {
    return tenantMessage == null ? line : line.addKeyValue(TENANT_MESSAGE, tenantMessage);
  }

  /**
   * Adds the exception's class name, then the other named values, to the line as its tenant
   * message. The exception's own message is left out because it can quote input.
   *
   * @param line the line to add the tenant message to
   * @param ex the exception whose class the line names
   * @param otherNamedValues alternating names and values, as {@link NamedValuesText#of} takes them
   * @return the line with its tenant message
   */
  public static LoggingEventBuilder withExceptionClass(
      LoggingEventBuilder line, Throwable ex, Object... otherNamedValues) {
    Object[] namedValues = new Object[otherNamedValues.length + 2];
    namedValues[0] = "exception";
    namedValues[1] = ex.getClass().getSimpleName();
    System.arraycopy(otherNamedValues, 0, namedValues, 2, otherNamedValues.length);
    return withTenantMessage(line, NamedValuesText.of(namedValues));
  }
}
