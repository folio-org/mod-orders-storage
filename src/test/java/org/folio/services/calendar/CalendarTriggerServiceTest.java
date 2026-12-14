package org.folio.services.calendar;

import static org.folio.services.calendar.CalendarIntent.ORDER_REVIEW_DUE;
import static org.folio.services.calendar.CalendarIntent.POL_SUBSCRIPTION_ENDING;
import static org.folio.services.calendar.CalendarTriggerService.MODULE_NAME;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.folio.dao.calendar.CalendarMatchRepository;
import org.folio.okapi.common.XOkapiHeaders;
import org.folio.rest.jaxrs.model.CalendarMatch;
import org.folio.rest.jaxrs.model.CalendarMatchEvent;
import org.folio.rest.jaxrs.model.CalendarTriggerEvent;
import org.folio.rest.jaxrs.model.CalendarTriggerRule;
import org.folio.rest.persist.DBClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import io.vertx.core.Future;

@ExtendWith(MockitoExtension.class)
public class CalendarTriggerServiceTest {

  private static final String TENANT_ID = "diku";
  private static final int CHUNK_SIZE = 2;
  private static final String FIRST_ID = "00000000-0000-0000-0000-000000000000";
  private static final List<String> TARGET_DATES = List.of("2026-11-02", "2026-11-09");

  @Mock
  private CalendarMatchRepository repository;
  @Mock
  private CalendarMatchProducer producer;
  @Mock
  private DBClient dbClient;
  private final Map<String, String> okapiHeaders = Map.of(XOkapiHeaders.TENANT, TENANT_ID);
  private CalendarTriggerService service;

  @BeforeEach
  void setUp() {
    service = new CalendarTriggerService(repository, producer, CHUNK_SIZE);
  }

  @Test
  void shouldPublishOneMatchEventPerPage() {
    var first = match("2026-11-02");
    var second = match("2026-11-09");
    var third = match("2026-11-09");
    when(repository.getMatches(ORDER_REVIEW_DUE, TARGET_DATES, FIRST_ID, CHUNK_SIZE, dbClient))
      .thenReturn(Future.succeededFuture(List.of(first, second)));
    when(repository.getMatches(ORDER_REVIEW_DUE, TARGET_DATES, second.getRecordId(), CHUNK_SIZE, dbClient))
      .thenReturn(Future.succeededFuture(List.of(third)));
    when(producer.sendMatchEvent(any(), eq(okapiHeaders))).thenReturn(Future.succeededFuture());
    var event = triggerEvent(rule(ORDER_REVIEW_DUE.getValue(), TARGET_DATES));

    var future = service.processTrigger(event, dbClient, okapiHeaders);

    assertEquals(3, future.result());
    var captor = ArgumentCaptor.forClass(CalendarMatchEvent.class);
    verify(producer, times(2)).sendMatchEvent(captor.capture(), eq(okapiHeaders));
    var sent = captor.getAllValues();
    assertEquals(List.of(first, second), sent.get(0).getMatches());
    assertEquals(List.of(third), sent.get(1).getMatches());
    sent.forEach(matchEvent -> {
      assertEquals(event.getId(), matchEvent.getTriggerEventId());
      assertEquals(TENANT_ID, matchEvent.getTenant());
      assertEquals(MODULE_NAME, matchEvent.getSourceModule());
      assertEquals(event.getBusinessDate(), matchEvent.getBusinessDate());
    });
    assertNotEquals(sent.get(0).getId(), sent.get(1).getId(), "every page is a separate event");
  }

  @Test
  void shouldPublishEveryMatchExactlyOnceWhenMatchesSpanSeveralPages() {
    var matches = List.of(match("2026-11-02"), match("2026-11-02"), match("2026-11-09"),
      match("2026-11-09"), match("2026-11-09"));

    when(repository.getMatches(eq(POL_SUBSCRIPTION_ENDING), eq(TARGET_DATES), anyString(), eq(CHUNK_SIZE), eq(dbClient)))
      .thenAnswer(invocation -> {
        String afterId = invocation.getArgument(2);
        var from = afterId.equals(FIRST_ID) ? 0 : indexOf(matches, afterId) + 1;
        return Future.succeededFuture(matches.subList(from, Math.min(from + CHUNK_SIZE, matches.size())));
      });
    when(producer.sendMatchEvent(any(), eq(okapiHeaders))).thenReturn(Future.succeededFuture());

    var result = service.processTrigger(triggerEvent(rule(POL_SUBSCRIPTION_ENDING.getValue(), TARGET_DATES)),
      dbClient, okapiHeaders);

    assertEquals(5, result.result());
    var captor = ArgumentCaptor.forClass(CalendarMatchEvent.class);
    verify(producer, times(3)).sendMatchEvent(captor.capture(), eq(okapiHeaders));
    var sent = captor.getAllValues().stream().flatMap(e -> e.getMatches().stream()).toList();
    assertEquals(matches, sent);
    assertEquals(List.of(2, 2, 1), captor.getAllValues().stream().map(e -> e.getMatches().size()).toList());
  }

  @Test
  void shouldStopAtEmptyPageWhenLastPageIsFull() {
    var firstCalendarMatch = match("2026-11-02");
    var secondCalendarMatch = match("2026-11-02");
    when(repository.getMatches(ORDER_REVIEW_DUE, TARGET_DATES, FIRST_ID, CHUNK_SIZE, dbClient))
      .thenReturn(Future.succeededFuture(List.of(firstCalendarMatch, secondCalendarMatch)));
    when(repository.getMatches(ORDER_REVIEW_DUE, TARGET_DATES, secondCalendarMatch.getRecordId(), CHUNK_SIZE, dbClient))
      .thenReturn(Future.succeededFuture(List.of()));
    when(producer.sendMatchEvent(any(), eq(okapiHeaders))).thenReturn(Future.succeededFuture());

    var result = service.processTrigger(triggerEvent(rule(ORDER_REVIEW_DUE.getValue(), TARGET_DATES)),
      dbClient, okapiHeaders);

    assertEquals(2, result.result());
    verify(producer, times(1)).sendMatchEvent(any(), any());
  }

  @Test
  void shouldPublishNothingWhenThereAreNoMatches() {
    when(repository.getMatches(ORDER_REVIEW_DUE, TARGET_DATES, FIRST_ID, CHUNK_SIZE, dbClient))
      .thenReturn(Future.succeededFuture(List.of()));

    var result = service.processTrigger(triggerEvent(rule(ORDER_REVIEW_DUE.getValue(), TARGET_DATES)),
      dbClient, okapiHeaders);

    assertEquals(0, result.result());
    verify(producer, never()).sendMatchEvent(any(), any());
  }

  @Test
  void shouldSkipUnsupportedIntentAndRuleWithoutDates() {
    CalendarTriggerEvent event = triggerEvent(
      rule("InvoicePaymentDue", TARGET_DATES),
      rule(ORDER_REVIEW_DUE.getValue(), List.of()),
      rule(ORDER_REVIEW_DUE.getValue(), Arrays.asList("", "  ", null)));

    var future = service.processTrigger(event, dbClient, okapiHeaders);

    assertEquals(0, future.result());
    verify(repository, never()).getMatches(any(), any(), anyString(), anyInt(), any());
    verify(producer, never()).sendMatchEvent(any(), any());
  }

  @Test
  void shouldDropBlankAndDuplicatedDates() {
    var targetDates = Arrays.asList("2026-11-02", " ", "2026-11-02", null, "2026-11-09");
    when(repository.getMatches(ORDER_REVIEW_DUE, TARGET_DATES, FIRST_ID, CHUNK_SIZE, dbClient))
      .thenReturn(Future.succeededFuture(List.of()));

    var result = service.processTrigger(
      triggerEvent(rule(ORDER_REVIEW_DUE.getValue(), targetDates)), dbClient, okapiHeaders);

    assertEquals(0, result.result());
    verify(repository).getMatches(ORDER_REVIEW_DUE, TARGET_DATES, FIRST_ID, CHUNK_SIZE, dbClient);
  }

  @Test
  void shouldProcessSupportedRulesAndSkipUnsupportedOnes() {
    CalendarMatch orderCalendarMatch = match("2026-11-02");
    CalendarMatch poLineCalendarMatch = match("2026-11-09");
    when(repository.getMatches(ORDER_REVIEW_DUE, TARGET_DATES, FIRST_ID, CHUNK_SIZE, dbClient))
      .thenReturn(Future.succeededFuture(List.of(orderCalendarMatch)));
    when(repository.getMatches(POL_SUBSCRIPTION_ENDING, TARGET_DATES, FIRST_ID, CHUNK_SIZE, dbClient))
      .thenReturn(Future.succeededFuture(List.of(poLineCalendarMatch)));
    when(producer.sendMatchEvent(any(), eq(okapiHeaders))).thenReturn(Future.succeededFuture());
    CalendarTriggerEvent event = triggerEvent(
      rule(ORDER_REVIEW_DUE.getValue(), TARGET_DATES),
      rule("SomeUnsupportedIntent", TARGET_DATES),
      rule(POL_SUBSCRIPTION_ENDING.getValue(), TARGET_DATES));

    var result = service.processTrigger(event, dbClient, okapiHeaders);

    assertEquals(2, result.result());
    verify(producer, times(2)).sendMatchEvent(any(), eq(okapiHeaders));
  }

  @Test
  void shouldFailAndStopWhenMatchEventIsNotSent() {
    var first = match("2026-11-02");
    var second = match("2026-11-02");
    when(repository.getMatches(ORDER_REVIEW_DUE, TARGET_DATES, FIRST_ID, CHUNK_SIZE, dbClient))
      .thenReturn(Future.succeededFuture(List.of(first, second)));
    when(producer.sendMatchEvent(any(), eq(okapiHeaders)))
      .thenReturn(Future.failedFuture(new IllegalStateException("broker down")));

    var result = service.processTrigger(triggerEvent(rule(ORDER_REVIEW_DUE.getValue(), TARGET_DATES)),
      dbClient, okapiHeaders);

    assertTrue(result.failed());
    verify(repository, times(1)).getMatches(any(CalendarIntent.class), any(), anyString(), anyInt(), any());
  }

  @Test
  void shouldFailWhenMatchesCannotBeLoaded() {
    when(repository.getMatches(ORDER_REVIEW_DUE, TARGET_DATES, FIRST_ID, CHUNK_SIZE, dbClient))
      .thenReturn(Future.failedFuture(new IllegalStateException("database error")));

    var result = service.processTrigger(triggerEvent(rule(ORDER_REVIEW_DUE.getValue(), TARGET_DATES)),
      dbClient, okapiHeaders);

    assertTrue(result.failed());
    verify(producer, never()).sendMatchEvent(any(), any());
  }

  private int indexOf(List<CalendarMatch> matches, String recordId) {
    return matches.stream().map(CalendarMatch::getRecordId).toList().indexOf(recordId);
  }

  private CalendarTriggerEvent triggerEvent(CalendarTriggerRule... rules) {
    return new CalendarTriggerEvent()
      .withId(UUID.randomUUID().toString())
      .withTenant(TENANT_ID)
      .withTargetModule(MODULE_NAME)
      .withBusinessDate("2026-11-02")
      .withRules(List.of(rules));
  }

  private CalendarTriggerRule rule(String intent, List<String> targetDates) {
    return new CalendarTriggerRule().withIntent(intent).withTargetDates(targetDates);
  }

  private CalendarMatch match(String targetDate) {
    return new CalendarMatch().withRecordId(UUID.randomUUID().toString()).withTargetDate(targetDate);
  }

}
