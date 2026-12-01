package no.nav.helse.spokelse.felles

import com.github.navikt.tbd_libs.kafka.ConsumerProducerFactory
import com.github.navikt.tbd_libs.kafka.RecordConsumer
import com.github.navikt.tbd_libs.rapids_and_rivers_api.RapidsConnection
import no.nav.sykepenger.libs.logging.loggError
import no.nav.sykepenger.libs.logging.loggInfo
import org.apache.kafka.clients.consumer.ConsumerConfig
import org.apache.kafka.clients.consumer.ConsumerRecord
import java.time.Duration
import java.util.Properties
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

// Leser en topic utenfor rapiden i sin egen tråd, og stopper rapiden når konsumeringen feiler.
internal class Konsument(
    private val topic: String,
    private val recordConsumer: RecordConsumer<*, *>,
) : RapidsConnection.StatusListener {
    private val startet = AtomicBoolean(false)
    private var tråd: Thread? = null

    override fun onReady(rapidsConnection: RapidsConnection) {
        if (!startet.compareAndSet(false, true)) return
        tråd =
            thread(name = topic) {
                loggInfo("Starter konsumering av $topic")
                try {
                    recordConsumer.run()
                    loggInfo("Stoppet konsumering av $topic")
                } catch (err: Throwable) {
                    loggError("Konsumeringen av $topic feilet. Stopper rapiden, slik at poden starter på nytt", err)
                    rapidsConnection.stop()
                }
            }
    }

    override fun onShutdown(rapidsConnection: RapidsConnection) {
        recordConsumer.stop()
        tråd?.join()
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
        ) = Konsument(topic, createRecordConsumer(groupId, listOf(topic), properties, håndterer))
    }
}
