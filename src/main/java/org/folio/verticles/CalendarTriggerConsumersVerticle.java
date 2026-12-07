package org.folio.verticles;

import org.folio.event.CalendarTriggerEventType;
import org.folio.event.handler.CalendarTriggerAsyncRecordHandler;
import org.folio.kafka.KafkaConfig;
import org.folio.kafka.KafkaTopicNameHelper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.ConfigurableBeanFactory;
import org.springframework.context.annotation.Scope;
import org.springframework.context.support.AbstractApplicationContext;
import org.springframework.stereotype.Component;

import io.vertx.core.Future;

@Component
@Scope(ConfigurableBeanFactory.SCOPE_PROTOTYPE)
public class CalendarTriggerConsumersVerticle extends AbstractConsumersVerticle<CalendarTriggerEventType> {

  @Autowired
  public CalendarTriggerConsumersVerticle(KafkaConfig kafkaConfig, AbstractApplicationContext springContext) {
    super(kafkaConfig, springContext);
  }

  /**
   * Creates the consumer of the calendar trigger events published by mod-notification-center.
   * The subscription pattern is {envId}.Default.{tenant}.NOTIFICATION_CALENDAR_TRIGGER.
   *
   * @return future with the result of the consumer creation
   */
  @Override
  protected Future<Void> createConsumers() {
    var eventType = CalendarTriggerEventType.NOTIFICATION_CALENDAR_TRIGGER;
    var subscriptionDefinition = KafkaTopicNameHelper.createSubscriptionDefinition(
      kafkaConfig.getEnvId(), KafkaTopicNameHelper.getDefaultNameSpace(), eventType.getTopicName());
    log.info("createConsumers:: Creating calendar trigger consumer with subscriptionPattern: {}",
      subscriptionDefinition.getSubscriptionPattern());
    return createConsumer(eventType, subscriptionDefinition, new CalendarTriggerAsyncRecordHandler(context, vertx))
      .mapEmpty();
  }
}
