package no.nav.helse.spokelse.felles

import com.github.navikt.tbd_libs.kafka.ConsumerProducerFactory
import com.github.navikt.tbd_libs.kafka.RecordConsumer
import com.github.navikt.tbd_libs.rapids_and_rivers_api.RapidsConnection
import no.nav.sykepenger.libs.logging.loggError
import no.nav.sykepenger.libs.logging.loggInfo
import org.apache.kafka.clients.consumer.ConsumerConfig
import org.apache.kafka.clients.consumer.ConsumerRecord
import org.apache.kafka.clients.producer.Producer
import tools.jackson.databind.JsonNode
import tools.jackson.module.kotlin.jacksonObjectMapper
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Properties
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

// Leser topics utenfor rapiden, hver i sin tråd. Produceren lukkes først når konsumentene har stoppet,
// slik at det håndtererne sender, blir sendt ferdig.
internal class Konsumenter(
    private val konsumenter: Map<String, RecordConsumer<*, *>>,
    private val producer: Producer<*, *>,
) : RapidsConnection.StatusListener {
    private val startet = AtomicBoolean(false)
    private val tråder = mutableListOf<Thread>()

    override fun onReady(rapidsConnection: RapidsConnection) {
        if (!startet.compareAndSet(false, true)) return
        konsumenter.forEach { (topic, konsument) ->
            tråder +=
                thread(name = topic) {
                    loggInfo("Starter konsumering av $topic")
                    try {
                        konsument.run()
                        loggInfo("Stoppet konsumering av $topic")
                    } catch (err: Throwable) {
                        loggError("Konsumeringen av $topic feilet. Stopper rapiden, slik at poden starter på nytt", err)
                        rapidsConnection.stop()
                    }
                }
        }
    }

    override fun onShutdown(rapidsConnection: RapidsConnection) {
        konsumenter.values.forEach { it.stop() }
        tråder.forEach { it.join() }
        producer.flush()
        producer.close()
    }

    internal companion object {
        private const val MAX_POLL_RECORDS = 200

        private val properties
            get() =
                Properties().apply {
                    put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest")
                    put(ConsumerConfig.MAX_POLL_RECORDS_CONFIG, "$MAX_POLL_RECORDS")
                    put(ConsumerConfig.MAX_POLL_INTERVAL_MS_CONFIG, "${Duration.ofSeconds(120 + MAX_POLL_RECORDS * 4L).toMillis()}")
                }

        internal fun ConsumerProducerFactory.konsument(
            groupId: String,
            topic: String,
            håndterer: (ConsumerRecord<String, String>) -> Unit,
        ) = topic to createRecordConsumer(groupId, listOf(topic), properties, håndterer)
    }
}

internal fun ConsumerRecord<*, String>.json(): JsonNode = objectMapper.readTree(value())

internal fun ConsumerRecord<*, *>.sendt(): LocalDateTime = Instant.ofEpochMilli(timestamp()).atZone(ZoneId.of("Europe/Oslo")).toLocalDateTime()

private val objectMapper = jacksonObjectMapper()
