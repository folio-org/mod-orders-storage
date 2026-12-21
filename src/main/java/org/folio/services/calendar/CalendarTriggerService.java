package org.folio.services.calendar;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.apache.commons.lang3.StringUtils;
import org.folio.dao.calendar.CalendarMatchRepository;
import org.folio.rest.jaxrs.model.CalendarMatch;
import org.folio.rest.jaxrs.model.CalendarMatchEvent;
import org.folio.rest.jaxrs.model.CalendarTriggerEvent;
import org.folio.rest.jaxrs.model.CalendarTriggerRule;
import org.folio.rest.persist.DBClient;

import io.vertx.core.Future;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;

/**
 * Finds the orders and order lines a calendar trigger event from mod-notification-center asks for and publishes them
 * as calendar match events, one event per page of matches. The service keeps no state, the same trigger event gives
 * the same matches.
 */
@Log4j2
@RequiredArgsConstructor
public class CalendarTriggerService {

  public static final String MODULE_NAME = "mod-orders-storage";
  private static final String FIRST_ID = "00000000-0000-0000-0000-000000000000";

  private final CalendarMatchRepository calendarMatchRepository;
  private final CalendarMatchProducer producer;
  private final int chunkSize;

  /**
   * Processes trigger event and publishes the matches of every rule of the event, one rule after another.
   *
   * @param event        the calendar trigger event
   * @param client       the DB client of the event's tenant
   * @param okapiHeaders the okapi headers of the event
   * @return future with the number of published matches
   */
  public Future<Integer> processTrigger(CalendarTriggerEvent event, DBClient client, Map<String, String> okapiHeaders) {
    log.debug("processTrigger:: Processing trigger event with id: '{}', businessDate: '{}', rules: {}",
      event.getId(), event.getBusinessDate(), event.getRules().size());
    Future<Integer> result = Future.succeededFuture(0);
    for (var rule : event.getRules()) {
      result = result.compose(total -> processRule(event, rule, client, okapiHeaders)
        .map(count -> total + count));
    }

    return result
      .onSuccess(total -> log.info("processTrigger:: Trigger event with id: '{}' processed, {} matches published",
        event.getId(), total))
      .onFailure(e -> log.error("processTrigger:: Failed to process trigger event with id: '{}'", event.getId(), e));
  }

  private Future<Integer> processRule(CalendarTriggerEvent event, CalendarTriggerRule rule, DBClient client,
                                      Map<String, String> okapiHeaders) {
    var intent = CalendarIntent.fromValue(rule.getIntent());
    if (intent.isEmpty()) {
      log.info(
        "processRule:: Intent '{}' of trigger event with id: '{}', tenantId: '{}' is not supported, skipping it",
        rule.getIntent(), event.getId(), event.getTenant());
      return Future.succeededFuture(0);
    }

    var targetDates = rule.getTargetDates().stream().filter(StringUtils::isNotBlank).distinct().toList();
    if (targetDates.isEmpty()) {
      log.debug("processRule:: Intent '{}' of trigger event with id: '{}' has no target dates, skipping it",
        rule.getIntent(), event.getId());
      return Future.succeededFuture(0);
    }
    return publishPages(event, intent.get(), targetDates, FIRST_ID, 0, client, okapiHeaders);
  }

  private Future<Integer> publishPages(CalendarTriggerEvent event, CalendarIntent intent, List<String> targetDates,
                                       String afterId, int published, DBClient dbClient,
                                       Map<String, String> okapiHeaders) {
    return calendarMatchRepository.getMatches(intent, targetDates, afterId, chunkSize, dbClient)
      .compose(page -> {
        if (page.isEmpty()) {
          return Future.succeededFuture(published);
        }
        return producer.sendMatchEvent(matchEvent(event, page), okapiHeaders)
          .compose(v -> page.size() < chunkSize
            ? Future.succeededFuture(published + page.size())
            : publishPages(event, intent, targetDates, page.getLast().getRecordId(), published + page.size(), dbClient,
              okapiHeaders));
      });
  }

  private CalendarMatchEvent matchEvent(CalendarTriggerEvent event, List<CalendarMatch> matches) {
    return new CalendarMatchEvent()
      .withId(UUID.randomUUID().toString())
      .withTriggerEventId(event.getId())
      .withTenant(event.getTenant())
      .withSourceModule(MODULE_NAME)
      .withBusinessDate(event.getBusinessDate())
      .withMatches(matches);
  }

}
