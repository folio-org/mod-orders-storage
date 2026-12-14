package org.folio.event.handler;

import static org.folio.services.calendar.CalendarTriggerService.MODULE_NAME;
import static org.folio.util.HeaderUtils.extractTenantFromHeaders;
import static org.folio.util.HeaderUtils.getHeaderMap;
import static org.folio.util.HeaderUtils.prepareHeaderForTenant;

import org.apache.commons.lang3.StringUtils;
import org.folio.rest.jaxrs.model.CalendarTriggerEvent;
import org.folio.rest.persist.DBClient;
import org.folio.services.calendar.CalendarTriggerService;
import org.folio.spring.SpringContextUtil;
import org.springframework.beans.factory.annotation.Autowired;

import io.vertx.core.Context;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.json.Json;
import io.vertx.kafka.client.consumer.KafkaConsumerRecord;
import lombok.extern.log4j.Log4j2;

/**
 * Processes the calendar trigger events addressed to this module, the events for other modules are skipped.
 */
@Log4j2
public class CalendarTriggerAsyncRecordHandler extends BaseAsyncRecordHandler<String, String> {

  static final String TARGET_MODULE_HEADER = "x-folio-target-module";

  @Autowired
  private CalendarTriggerService calendarTriggerService;

  public CalendarTriggerAsyncRecordHandler(Context context, Vertx vertx) {
    super(vertx, context);
    SpringContextUtil.autowireDependencies(this, context);
  }

  @Override
  public Future<String> handle(KafkaConsumerRecord<String, String> kafkaRecord) {
    try {
      var headers = getHeaderMap(kafkaRecord.headers());
      var targetModule = headers.get(TARGET_MODULE_HEADER);
      if (!MODULE_NAME.equals(targetModule)) {
        log.info("handle:: Skipping trigger event for module: '{}' from topic: '{}'", targetModule, kafkaRecord.topic());
        return Future.succeededFuture(kafkaRecord.key());
      }

      var event = Json.decodeValue(kafkaRecord.value(), CalendarTriggerEvent.class);
      var tenantId = StringUtils.isNotBlank(event.getTenant()) ? event.getTenant() : extractTenantFromHeaders(headers);
      var dbClient = createDBClient(tenantId);
      return calendarTriggerService.processTrigger(event, dbClient, prepareHeaderForTenant(tenantId, headers))
        .map(kafkaRecord.key());
    } catch (Exception e) {
      log.error("handle:: Failed to process trigger event from topic: '{}', offset: {}",
        kafkaRecord.topic(), kafkaRecord.offset(), e);
      return Future.failedFuture(e);
    }
  }

}
