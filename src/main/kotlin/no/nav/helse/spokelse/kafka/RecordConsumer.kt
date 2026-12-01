package no.nav.helse.spokelse.kafka

import com.github.navikt.tbd_libs.kafka.ConsumerProducerFactory
import org.apache.kafka.clients.consumer.ConsumerConfig
import org.apache.kafka.clients.consumer.ConsumerRecord
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Properties

private const val MAX_POLL_RECORDS = 200

private val properties
    get() =
        Properties().apply {
            put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest")
            put(ConsumerConfig.MAX_POLL_RECORDS_CONFIG, "$MAX_POLL_RECORDS")
            put(ConsumerConfig.MAX_POLL_INTERVAL_MS_CONFIG, "${Duration.ofSeconds(120 + MAX_POLL_RECORDS * 4L).toMillis()}")
        }

internal fun ConsumerProducerFactory.recordConsumer(
    groupId: String,
    topic: String,
    håndterer: (json: JsonNode, sendt: LocalDateTime) -> Unit,
) = createRecordConsumer(groupId, listOf(topic), properties) { record -> håndterer(JsonMapper.shared().readTree(record.value()), record.sendt()) }

internal fun ConsumerRecord<*, *>.sendt(): LocalDateTime = Instant.ofEpochMilli(timestamp()).atZone(ZoneId.of("Europe/Oslo")).toLocalDateTime()
