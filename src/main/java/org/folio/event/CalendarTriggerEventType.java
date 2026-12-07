package org.folio.event;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

@RequiredArgsConstructor
@Getter
public enum CalendarTriggerEventType {
  NOTIFICATION_CALENDAR_TRIGGER("NOTIFICATION_CALENDAR_TRIGGER");

  private final String topicName;
}
