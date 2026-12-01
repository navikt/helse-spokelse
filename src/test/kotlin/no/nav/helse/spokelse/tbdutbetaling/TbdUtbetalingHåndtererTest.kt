package no.nav.helse.spokelse.tbdutbetaling

import kotliquery.sessionOf
import no.nav.helse.spokelse.AbstractE2ETest
import no.nav.helse.spokelse.UtbetalingVarsel
import no.nav.helse.spokelse.felles.Personidentifikator
import no.nav.helse.spokelse.felles.asSQL
import no.nav.helse.spokelse.felles.lagConsumerRecord
import no.nav.helse.spokelse.felles.single
import no.nav.helse.spokelse.gjenstaendesykedager.SisteVedtak
import no.nav.helse.spokelse.januar
import org.apache.kafka.clients.producer.MockProducer
import org.apache.kafka.common.serialization.StringSerializer
import org.awaitility.Awaitility.await
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.postgresql.util.PSQLException
import tools.jackson.module.kotlin.jacksonObjectMapper
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit

internal class TbdUtbetalingHåndtererTest : AbstractE2ETest() {
    @Test
    fun `ingenting lagres og ingen bø sendes når en av de siste skrivingene feiler`() {
        val melding =
            utbetalingUtbetalt(
                arbeidsgiverOppdrag = Oppdrag("arbeid", listOf(Utbetalingslinje(1.januar, 31.januar, 100.0, dagsats = 1000, totalbeløp = 1000))),
            )

        medFeilVedLagringAvUtbetalingslinjer {
            assertThrows<PSQLException> { tbdUtbetalingHåndterer.håndter(melding, SENDT) }
        }

        assertEquals(0, antallRåmeldinger())
        assertEquals(emptyList<Utbetaling>(), tbdUtbetalingDao.hentUtbetalinger(FØDSELSNUMMER))
        assertNull(gjenståendeSykedagerDao.sisteVedtak(Personidentifikator(FØDSELSNUMMER)))
        assertEquals(emptyList<Any>(), booProducer.history())
    }

    @Test
    fun `sier bø etter lagret utbetaling`() {
        val oppdrag = Oppdrag("arbeid", listOf(Utbetalingslinje(1.januar, 31.januar, 100.0, dagsats = 1000, totalbeløp = 1000)))
        tbdUtbetalingHåndterer.håndter(utbetalingUtbetalt(arbeidsgiverOppdrag = oppdrag), SENDT)

        assertEquals(1, tbdUtbetalingDao.hentUtbetalinger(FØDSELSNUMMER).size)
        assertBø(FØDSELSNUMMER, 1.januar)
    }

    @Test
    fun `lagrer utbetalingen fra en melding på topicen med tidspunktet meldingen ble sendt i Oslo-tid`() {
        val oppdrag = Oppdrag("arbeid", listOf(Utbetalingslinje(1.januar, 31.januar, 100.0, dagsats = 1000, totalbeløp = 1000)))
        tbdUtbetalingHåndterer.håndter(lagConsumerRecord(TbdUtbetalingHåndterer.TOPIC, utbetalingUtbetalt(arbeidsgiverOppdrag = oppdrag).toString(), Instant.parse("2023-02-01T11:00:00Z")))

        assertEquals(LocalDateTime.parse("2023-02-01T12:00:00"), tbdUtbetalingDao.hentUtbetalinger(FØDSELSNUMMER).single().sistUtbetalt)
    }

    @Test
    fun `sier bø etter lagret annullering`() {
        tbdUtbetalingHåndterer.håndter(utbetalingAnnullert(arbeidsgiverFagsystemId = "arbeid", fom = 2.januar), SENDT)

        assertEquals(1, antallRåmeldinger())
        assertBø(FØDSELSNUMMER, 2.januar)
    }

    @Test
    fun `kaster når bø ikke blir sendt`() {
        val producer = MockProducer(false, null, StringSerializer(), StringSerializer())
        val håndterer = TbdUtbetalingHåndterer(::dataSource, tbdUtbetalingDao, gjenståendeSykedagerDao, gamleUtbetalingerDao, UtbetalingVarsel(producer))

        val håndtering = CompletableFuture.runAsync { håndterer.håndter(utbetalingAnnullert(arbeidsgiverFagsystemId = "arbeid"), SENDT) }
        await().until { producer.history().size == 1 }
        producer.errorNext(RuntimeException("Kafka er nede"))

        assertThrows<ExecutionException> { håndtering.get(10, TimeUnit.SECONDS) }
    }

    @Test
    fun `sier ikke bø for vedtak uten utbetaling`() {
        tbdUtbetalingHåndterer.håndter(utbetalingUtbetalt(event = "utbetaling_uten_utbetaling", gjenståendeSykedager = 0), SENDT)

        assertEquals(1, antallRåmeldinger())
        assertEquals(SisteVedtak(0, 31.januar, LocalDate.parse("2018-12-28")), gjenståendeSykedagerDao.sisteVedtak(Personidentifikator(FØDSELSNUMMER)))
        assertEquals(emptyList<Any>(), booProducer.history())
    }

    @Test
    fun `lagrer ingenting for ukjent event`() {
        tbdUtbetalingHåndterer.håndter(utbetalingUtbetalt(event = "noe_annet"), SENDT)

        assertEquals(0, antallRåmeldinger())
        assertEquals(emptyList<Any>(), booProducer.history())
    }

    @Test
    fun `lagrer utbetalingen selv om vedtaket mangler gyldig periode`() {
        val oppdrag = Oppdrag("arbeid", listOf(Utbetalingslinje(1.januar, 31.januar, 100.0, dagsats = 1000, totalbeløp = 1000)))
        tbdUtbetalingHåndterer.håndter(utbetalingUtbetalt(arbeidsgiverOppdrag = oppdrag, fom = LocalDate.MIN), SENDT)

        assertNull(gjenståendeSykedagerDao.sisteVedtak(Personidentifikator(FØDSELSNUMMER)))
        assertEquals(1, tbdUtbetalingDao.hentUtbetalinger(FØDSELSNUMMER).size)
    }

    private fun assertBø(
        personidentifikator: String,
        fraOgMed: LocalDate,
    ) {
        val bø = booProducer.history().single()
        assertEquals("tbd.boo", bø.topic())
        val melding = objectMapper.readTree(bø.value())
        assertEquals(personidentifikator, melding.path("personidentifikator").asString())
        assertEquals("$fraOgMed", melding.path("fraOgMed").asString())
    }

    private fun medFeilVedLagringAvUtbetalingslinjer(block: () -> Unit) {
        sql(
            """
            CREATE FUNCTION feil_ved_lagring() RETURNS trigger AS ${'$'}${'$'} BEGIN RAISE EXCEPTION 'Feil ved lagring'; END; ${'$'}${'$'} LANGUAGE plpgsql;
            CREATE TRIGGER feil_ved_lagring BEFORE INSERT ON tbdutbetaling_utbetalingslinje FOR EACH ROW EXECUTE FUNCTION feil_ved_lagring();
            """,
        )
        try {
            block()
        } finally {
            sql(
                """
                DROP TRIGGER feil_ved_lagring ON tbdutbetaling_utbetalingslinje;
                DROP FUNCTION feil_ved_lagring();
                """,
            )
        }
    }

    private fun sql(statement: String) {
        sessionOf(dataSource).use { it.run(asSQL(statement).asExecute) }
    }

    private fun antallRåmeldinger() = asSQL("SELECT count(1) FROM tbdUtbetaling_Melding").single(dataSource) { it.int(1) }

    private companion object {
        private const val FØDSELSNUMMER = "12345678911"
        private val SENDT = LocalDateTime.parse("2023-02-01T12:00:00")
        private val objectMapper = jacksonObjectMapper()
    }
}
