package org.folio.dao.calendar;

import java.util.List;

import org.folio.rest.jaxrs.model.CalendarMatch;
import org.folio.rest.persist.DBClient;

import io.vertx.core.Future;
import org.folio.services.calendar.CalendarIntent;

public interface CalendarMatchRepository {

  /**
   * Finds one page of the records matching the intent, ordered by record id.
   *
   * @param intent      the calendar-based intent
   * @param targetDates the dates (YYYY-MM-DD) the record's date must equal one of
   * @param afterId     the id of the last record of the previous page, records with greater ids are returned
   * @param limit       the maximum number of records to return
   * @param dbClient    the db client of the tenant
   * @return future with the matches, intent and entity type are populated
   */
  Future<List<CalendarMatch>> getMatches(CalendarIntent intent, List<String> targetDates, String afterId, int limit,
                                         DBClient dbClient);

}
