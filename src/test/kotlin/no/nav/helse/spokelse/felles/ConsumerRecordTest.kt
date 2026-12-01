package no.nav.helse.spokelse.felles

import org.apache.kafka.clients.consumer.ConsumerRecord
import org.apache.kafka.common.header.internals.RecordHeaders
import org.apache.kafka.common.record.TimestampType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDateTime
import java.util.Optional

internal class ConsumerRecordTest {
    @Test
    fun `tidspunktet meldingen ble sendt, er i Oslo-tid`() {
        val record = lagConsumerRecord(sendt = Instant.parse("2023-02-01T11:00:00Z"))

        assertEquals(LocalDateTime.parse("2023-02-01T12:00:00"), record.sendt())
    }

    private fun lagConsumerRecord(sendt: Instant) =
        ConsumerRecord(
            "topic",
            0,
            0L,
            sendt.toEpochMilli(),
            TimestampType.CREATE_TIME,
            0,
            0,
            "nøkkel",
            "{}",
            RecordHeaders(),
            Optional.empty(),
        )
}
