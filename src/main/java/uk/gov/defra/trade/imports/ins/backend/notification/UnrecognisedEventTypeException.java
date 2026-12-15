package uk.gov.defra.trade.imports.ins.backend.notification;

import lombok.Getter;

@Getter
public class UnrecognisedEventTypeException extends SqsNonRetryableException {

    private final String eventType;

    public UnrecognisedEventTypeException(String eventType) {
        super("Unrecognised eventType");
        this.eventType = eventType;
    }
}
