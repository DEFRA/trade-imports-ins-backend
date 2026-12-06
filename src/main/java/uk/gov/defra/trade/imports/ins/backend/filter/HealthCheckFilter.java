package uk.gov.defra.trade.imports.ins.backend.filter;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.filter.Filter;
import ch.qos.logback.core.spi.FilterReply;

public class HealthCheckFilter extends Filter<ILoggingEvent> {

    @Override
    public FilterReply decide(ILoggingEvent event) {
        if (event.getMDCPropertyMap() == null) {
            return FilterReply.NEUTRAL;
        }

        String urlPath = event.getMDCPropertyMap().get(RequestTracingFilter.MDC_URL_PATH);
        if (urlPath != null && urlPath.contains("/health")) {
            return FilterReply.DENY;
        }

        return FilterReply.NEUTRAL;
    }
}
