package no.nav.helse.spokelse.felles

import org.apache.kafka.clients.consumer.ConsumerRecord
import org.apache.kafka.common.header.internals.RecordHeaders
import org.apache.kafka.common.record.TimestampType
import java.time.Instant
import java.util.Optional

internal fun lagConsumerRecord(
    topic: String,
    verdi: String,
    sendt: Instant = Instant.now(),
) = ConsumerRecord<String, String>(
    topic,
    0,
    0L,
    sendt.toEpochMilli(),
    TimestampType.CREATE_TIME,
    0,
    verdi.length,
    "nøkkel",
    verdi,
    RecordHeaders(),
    Optional.empty(),
)
