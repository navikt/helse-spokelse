package no.nav.helse.spokelse.felles

import com.github.navikt.tbd_libs.kafka.ConsumerProducerFactory
import org.apache.kafka.clients.consumer.ConsumerConfig
import org.apache.kafka.clients.consumer.ConsumerRecord
import java.time.Duration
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
    håndterer: (ConsumerRecord<String, String>) -> Unit,
) = createRecordConsumer(groupId, listOf(topic), properties, håndterer)
