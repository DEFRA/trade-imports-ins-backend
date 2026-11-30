package uk.gov.defra.trade.imports.ins.backend.logging;

import org.slf4j.MDC;

public final class TraceContext {

  public static final String MDC_TRACE_ID = "trace.id";

  private TraceContext() {}

  public static void runWithTraceId(String traceId, Runnable work) {
    String enclosingTraceId = MDC.get(MDC_TRACE_ID);
    MDC.put(MDC_TRACE_ID, traceId);
    try {
      work.run();
    } finally {
      if (enclosingTraceId == null) {
        MDC.remove(MDC_TRACE_ID);
      } else {
        MDC.put(MDC_TRACE_ID, enclosingTraceId);
      }
    }
  }
}
