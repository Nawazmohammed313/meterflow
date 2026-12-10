package com.meterflow.config;

import com.meterflow.ingestion.UsageEventRequest;
import java.util.HashMap;
import java.util.Map;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.annotation.EnableKafka;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.listener.ContainerProperties;
import org.springframework.kafka.support.serializer.JsonDeserializer;
import org.springframework.kafka.support.serializer.JsonSerializer;

/**
 * Kafka transport for usage events.
 *
 * <p>Topic {@code usage-events}, 3 partitions, keyed by subject so all events for one customer land
 * on the same partition (ordering per subject, parallelism across subjects). Consumers use manual
 * ack after the ingest transaction commits, so a crash re-delivers — and the idempotency key makes
 * re-delivery harmless. See ADR-0001.
 */
@Configuration
@EnableKafka
public class KafkaConfig {

  public static final String USAGE_EVENTS_TOPIC = "usage-events";

  /**
   * Async aggregation worker group (ADR-0011). Separate from the ingestion group so the worker and
   * the ingest consumer each get every event: the ingest consumer persists, the worker applies.
   */
  public static final String AGGREGATION_GROUP_ID = "meterflow-aggregation";

  /**
   * Dead-letter topic: events that could not be ingested after the consumer's attempt. See
   * docs/runbooks/dlq-replay.md.
   */
  public static final String USAGE_EVENTS_DLQ_TOPIC = "usage-events-dlq";

  @Value("${spring.kafka.bootstrap-servers:localhost:9092}")
  private String bootstrapServers;

  @Bean
  public NewTopic usageEventsTopic() {
    return new NewTopic(USAGE_EVENTS_TOPIC, 3, (short) 1);
  }

  @Bean
  public NewTopic usageEventsDlqTopic() {
    return new NewTopic(USAGE_EVENTS_DLQ_TOPIC, 1, (short) 1);
  }

  @Bean
  public ProducerFactory<String, UsageEventRequest> producerFactory() {
    Map<String, Object> props = new HashMap<>();
    props.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
    props.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
    props.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, JsonSerializer.class);
    // Idempotent producer: no duplicate writes from producer retries.
    props.put(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, true);
    props.put(ProducerConfig.ACKS_CONFIG, "all");
    return new DefaultKafkaProducerFactory<>(props);
  }

  @Bean
  public KafkaTemplate<String, UsageEventRequest> kafkaTemplate(
      ProducerFactory<String, UsageEventRequest> producerFactory) {
    return new KafkaTemplate<>(producerFactory);
  }

  @Bean
  public ConsumerFactory<String, UsageEventRequest> consumerFactory() {
    Map<String, Object> props = new HashMap<>();
    props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
    props.put(ConsumerConfig.GROUP_ID_CONFIG, "meterflow-ingestion");
    props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
    props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, JsonDeserializer.class);
    props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
    props.put(JsonDeserializer.TRUSTED_PACKAGES, "com.meterflow.*");
    props.put(JsonDeserializer.VALUE_DEFAULT_TYPE, UsageEventRequest.class.getName());
    return new DefaultKafkaConsumerFactory<>(props);
  }

  @Bean
  public ConcurrentKafkaListenerContainerFactory<String, UsageEventRequest>
      kafkaListenerContainerFactory(ConsumerFactory<String, UsageEventRequest> consumerFactory) {
    ConcurrentKafkaListenerContainerFactory<String, UsageEventRequest> factory =
        new ConcurrentKafkaListenerContainerFactory<>();
    factory.setConsumerFactory(consumerFactory);
    // Ack only after the ingest transaction commits; a crash re-delivers
    // and the transaction_id dedup absorbs the duplicate.
    factory.getContainerProperties().setAckMode(ContainerProperties.AckMode.RECORD);
    factory.setConcurrency(3);
    return factory;
  }

  /**
   * The aggregation worker's listener factory (ADR-0011). A separate factory — and therefore a
   * separate thread pool — from the ingest consumer: the bulkhead between ingest threads and
   * aggregation threads. Same ack semantics (ack after the apply transaction), same concurrency,
   * different consumer group.
   */
  @Bean
  public ConcurrentKafkaListenerContainerFactory<String, UsageEventRequest>
      aggregationKafkaListenerContainerFactory(
          ConsumerFactory<String, UsageEventRequest> consumerFactory) {
    ConcurrentKafkaListenerContainerFactory<String, UsageEventRequest> factory =
        new ConcurrentKafkaListenerContainerFactory<>();
    factory.setConsumerFactory(consumerFactory);
    factory.getContainerProperties().setAckMode(ContainerProperties.AckMode.RECORD);
    factory.setConcurrency(3);
    return factory;
  }
}
