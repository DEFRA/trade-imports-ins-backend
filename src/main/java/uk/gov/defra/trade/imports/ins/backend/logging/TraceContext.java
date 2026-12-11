package uk.gov.defra.trade.imports.ins.backend.logging;

import static uk.gov.defra.trade.imports.ins.backend.logging.LogFields.TRACE_ID;

import org.slf4j.MDC;

public final class TraceContext {

  private TraceContext() {}

  public static void runWithTraceId(String traceId, Runnable work) {
    String enclosingTraceId = MDC.get(TRACE_ID);
    MDC.put(TRACE_ID, traceId);
    try {
      work.run();
    } finally {
      if (enclosingTraceId == null) {
        MDC.remove(TRACE_ID);
      } else {
        MDC.put(TRACE_ID, enclosingTraceId);
      }
    }
  }
}
