package org.folio.services.calendar;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

import java.util.Arrays;
import java.util.Optional;

@Getter
@RequiredArgsConstructor
public enum CalendarIntent {

  ORDER_REVIEW_DUE("OrderReviewDue", CalendarIntent.ORDER_ENTITY_TYPE),
  ORDER_RENEWAL_DUE("OrderRenewalDue", CalendarIntent.ORDER_ENTITY_TYPE),
  ORDER_REVIEW_PERIOD_OPEN("OrderReviewPeriodOpen", CalendarIntent.ORDER_ENTITY_TYPE),
  POL_SUBSCRIPTION_ENDING("POLSubscriptionEnding", CalendarIntent.ORDER_LINE_ENTITY_TYPE);

  public static final String ORDER_ENTITY_TYPE = "order";
  public static final String ORDER_LINE_ENTITY_TYPE = "order-line";

  private final String value;
  private final String entityType;

  public static Optional<CalendarIntent> fromValue(String value) {
    return Arrays.stream(values())
      .filter(intent -> intent.value.equals(value))
      .findFirst();
  }
}
