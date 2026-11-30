package uk.gov.defra.trade.imports.ins.backend.metrics;

public enum Dependency {
  MONGODB("mongodb", AvailabilitySource.MONGO_SERVER_CHECKS),
  SQS("sqs", AvailabilitySource.LAST_CALL);

  public enum AvailabilitySource {
    MONGO_SERVER_CHECKS,
    LAST_CALL
  }

  private final String tagValue;
  private final AvailabilitySource availabilitySource;

  Dependency(String tagValue, AvailabilitySource availabilitySource) {
    this.tagValue = tagValue;
    this.availabilitySource = availabilitySource;
  }

  public String tagValue() {
    return tagValue;
  }

  public AvailabilitySource availabilitySource() {
    return availabilitySource;
  }
}
