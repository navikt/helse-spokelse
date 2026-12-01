package no.nav.helse.spokelse.felles

import org.apache.kafka.clients.consumer.ConsumerRecord
import tools.jackson.databind.JsonNode
import tools.jackson.module.kotlin.jacksonObjectMapper
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

internal fun ConsumerRecord<*, String>.json(): JsonNode = objectMapper.readTree(value())

internal fun ConsumerRecord<*, *>.sendt(): LocalDateTime = Instant.ofEpochMilli(timestamp()).atZone(ZoneId.of("Europe/Oslo")).toLocalDateTime()

private val objectMapper = jacksonObjectMapper()
