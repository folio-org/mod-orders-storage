package org.folio.dao.calendar;

import static org.folio.models.TableNames.PO_LINE_TABLE;
import static org.folio.models.TableNames.PURCHASE_ORDER_TABLE;
import static org.folio.rest.persist.PostgresClient.convertToPsqlStandard;

import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.StreamSupport;

import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.folio.rest.jaxrs.model.CalendarMatch;
import org.folio.rest.jaxrs.model.CalendarMatchIdentifiers;
import org.folio.rest.persist.DBClient;

import io.vertx.core.Future;
import io.vertx.core.json.JsonArray;
import io.vertx.sqlclient.Row;
import io.vertx.sqlclient.Tuple;
import org.folio.services.calendar.CalendarIntent;

public class CalendarMatchPostgresRepository implements CalendarMatchRepository {

  private static final Logger log = LogManager.getLogger();

  private static final String ORDER_COLUMNS = """
    jsonb->'metadata'->>'createdByUserId' AS created_by_user_id,
    jsonb->>'poNumber' AS po_number,
    jsonb->>'assignedTo' AS assigned_to,
    jsonb->>'acqUnitIds' AS acq_unit_ids
    """;

  private static final String ORDER_REVIEW_DUE_SQL = """
    SELECT id,
           left(jsonb->'ongoing'->>'reviewDate', 10) AS target_date,
           %4$s
    FROM %1$s.%2$s
    WHERE jsonb->>'orderType' = 'Ongoing'
      AND jsonb->'ongoing'->>'isSubscription' IS DISTINCT FROM 'true'
      AND left(jsonb->'ongoing'->>'reviewDate', 10) = ANY($1)
      AND id > $2
    ORDER BY id
    LIMIT $3
    """;

  private static final String ORDER_RENEWAL_DUE_SQL = """
    SELECT id,
           left(jsonb->'ongoing'->>'renewalDate', 10) AS target_date,
           %4$s
    FROM %1$s.%2$s
    WHERE jsonb->>'orderType' = 'Ongoing'
      AND jsonb->'ongoing'->>'isSubscription' = 'true'
      AND left(jsonb->'ongoing'->>'renewalDate', 10) = ANY($1)
      AND id > $2
    ORDER BY id
    LIMIT $3
    """;

  // The conditions of the inner query repeat the predicate of the partial index purchase_order_review_period_open
  // (calendar_trigger_indexes.sql), keep them in sync. The CASE protects the casts from malformed values: the planner
  // may evaluate the outer condition on target_date before the inner conditions.
  private static final String ORDER_REVIEW_PERIOD_OPEN_SQL = """
    SELECT *
    FROM (
      SELECT id,
             CASE WHEN jsonb->'ongoing'->>'reviewPeriod' ~ '^[1-9][0-9]{0,4}$'
                   AND jsonb->'ongoing'->>'renewalDate' ~ '^[0-9]{4}-[0-9]{2}-[0-9]{2}'
                  THEN to_char(left(jsonb->'ongoing'->>'renewalDate', 10)::date
                               - (jsonb->'ongoing'->>'reviewPeriod')::int, 'YYYY-MM-DD')
             END AS target_date,
             %4$s
      FROM %1$s.%2$s
      WHERE jsonb->>'orderType' = 'Ongoing'
        AND jsonb->'ongoing'->>'isSubscription' = 'true'
        AND jsonb->'ongoing'->>'reviewPeriod' ~ '^[1-9][0-9]{0,4}$'
        AND jsonb->'ongoing'->>'renewalDate' ~ '^[0-9]{4}-[0-9]{2}-[0-9]{2}'
        AND id > $2
    ) orders
    WHERE target_date = ANY($1)
    ORDER BY id
    LIMIT $3
    """;

  private static final String POL_SUBSCRIPTION_ENDING_SQL = """
    SELECT l.id,
           left(l.jsonb->'details'->>'subscriptionTo', 10) AS target_date,
           l.jsonb->'metadata'->>'createdByUserId' AS created_by_user_id,
           l.jsonb->>'poLineNumber' AS po_line_number,
           l.jsonb->>'titleOrPackage' AS title_or_package,
           l.jsonb->>'purchaseOrderId' AS parent_id,
           o.jsonb->>'assignedTo' AS assigned_to,
           o.jsonb->>'acqUnitIds' AS acq_unit_ids
    FROM %1$s.%3$s l
    LEFT JOIN %1$s.%2$s o ON o.id = l.purchaseorderid
    WHERE left(l.jsonb->'details'->>'subscriptionTo', 10) = ANY($1)
      AND l.id > $2
    ORDER BY l.id
    LIMIT $3
    """;

  @Override
  public Future<List<CalendarMatch>> getMatches(CalendarIntent intent, List<String> targetDates, String afterId,
                                                int limit, DBClient dbClient) {
    log.debug("getMatches:: Fetching up to {} matches of intent '{}' after id: '{}' for dates: {}",
      limit, intent.getValue(), afterId, targetDates);
    var query = getMatchQuery(intent);
    var sql = query.sql().formatted(convertToPsqlStandard(dbClient.getTenantId()),
      PURCHASE_ORDER_TABLE, PO_LINE_TABLE, ORDER_COLUMNS);
    var params = Tuple.of(targetDates.toArray(String[]::new), UUID.fromString(afterId), limit);

    return dbClient.getPgClient().execute(sql, params)
      .map(rows -> StreamSupport.stream(rows.spliterator(), false).map(query.mapper()).toList())
      .onFailure(t -> log.error("getMatches:: Failed to fetch matches of intent '{}' for dates: {}",
        intent.getValue(), targetDates, t));
  }

  private MatchQuery getMatchQuery(CalendarIntent intent) {
    return switch (intent) {
      case ORDER_REVIEW_DUE -> new MatchQuery(ORDER_REVIEW_DUE_SQL, row -> toOrderMatch(intent, row));
      case ORDER_RENEWAL_DUE -> new MatchQuery(ORDER_RENEWAL_DUE_SQL, row -> toOrderMatch(intent, row));
      case ORDER_REVIEW_PERIOD_OPEN -> new MatchQuery(ORDER_REVIEW_PERIOD_OPEN_SQL, row -> toOrderMatch(intent, row));
      case POL_SUBSCRIPTION_ENDING -> new MatchQuery(POL_SUBSCRIPTION_ENDING_SQL, this::toPoLineMatch);
    };
  }

  private CalendarMatch toOrderMatch(CalendarIntent intent, Row row) {
    return baseMatch(intent, row)
      .withIdentifiers(identifiers("poNumber", row.getString("po_number")))
      .withAssigneeUserIds(assignees(row))
      .withAcqUnitIds(acqUnitIds(row));
  }

  private CalendarMatch toPoLineMatch(Row row) {
    return baseMatch(CalendarIntent.POL_SUBSCRIPTION_ENDING, row)
      .withIdentifiers(identifiers("poLineNumber", row.getString("po_line_number"),
        "titleOrPackage", row.getString("title_or_package")))
      .withParentId(row.getString("parent_id"))
      .withAssigneeUserIds(assignees(row))
      .withAcqUnitIds(acqUnitIds(row));
  }

  private CalendarMatch baseMatch(CalendarIntent intent, Row row) {
    return new CalendarMatch()
      .withIntent(intent.getValue())
      .withEntityType(intent.getEntityType())
      .withRecordId(row.getUUID("id").toString())
      .withTargetDate(row.getString("target_date"))
      .withCreatedByUserId(row.getString("created_by_user_id"));
  }

  private CalendarMatchIdentifiers identifiers(String... namesAndValues) {
    var identifiers = new CalendarMatchIdentifiers();
    for (int i = 0; i < namesAndValues.length; i += 2) {
      if (StringUtils.isNotBlank(namesAndValues[i + 1])) {
        identifiers.setAdditionalProperty(namesAndValues[i], namesAndValues[i + 1]);
      }
    }
    return identifiers;
  }

  private List<String> assignees(Row row) {
    var assignedTo = row.getString("assigned_to");
    return StringUtils.isBlank(assignedTo) ? List.of() : List.of(assignedTo);
  }

  private List<String> acqUnitIds(Row row) {
    var acqUnitIds = row.getString("acq_unit_ids");
    return StringUtils.isBlank(acqUnitIds)
      ? List.of() : new JsonArray(acqUnitIds).stream().map(String::valueOf).toList();
  }

  private record MatchQuery(String sql, Function<Row, CalendarMatch> mapper) {}

}
