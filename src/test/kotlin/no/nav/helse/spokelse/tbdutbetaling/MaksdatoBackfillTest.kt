package no.nav.helse.spokelse.tbdutbetaling

import kotliquery.queryOf
import kotliquery.sessionOf
import no.nav.helse.spokelse.AbstractE2ETest
import no.nav.helse.spokelse.felles.Personidentifikator
import no.nav.helse.spokelse.januar
import no.nav.sykepenger.libs.testing.testdata.lagIdentitetsnummer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.UUID

internal class MaksdatoBackfillTest : AbstractE2ETest() {
    private val fødselsnummer = lagIdentitetsnummer()

    @BeforeEach
    fun nullstillFremdrift() {
        sql("UPDATE maksdato_backfill SET siste_id = 0, ferdig = false")
    }

    @Test
    fun `fyller maksdato fra den lagrede meldingen, i bolker`() {
        val første = lagreUtbetaling(maksdato = LocalDate.parse("2024-12-11"))
        val andre = lagreUtbetaling(maksdato = LocalDate.parse("2025-04-24"))
        sql("UPDATE tbdUtbetaling_Utbetaling SET maksdato = NULL")
        sql("UPDATE gjenstående_sykedager SET maksdato = NULL")

        kjørBackfill(bolkstørrelse = 1)

        val forventet = mapOf(første to LocalDate.parse("2024-12-11"), andre to LocalDate.parse("2025-04-24"))
        assertEquals(forventet, maksdatoer("SELECT korrelasjonsId AS id, maksdato FROM tbdUtbetaling_Utbetaling"))
        assertEquals(forventet, maksdatoer("SELECT korrelasjons_id AS id, maksdato FROM gjenstående_sykedager"))
    }

    @Test
    fun `endrer ikke rader som allerede har maksdato, og kan kjøres flere ganger`() {
        val korrelasjonsId = lagreUtbetaling(maksdato = LocalDate.parse("2024-12-11"))
        sql("UPDATE tbdUtbetaling_Utbetaling SET maksdato = '2030-01-01'")
        sql("UPDATE gjenstående_sykedager SET maksdato = '2030-01-01'")

        kjørBackfill()
        sql("UPDATE maksdato_backfill SET siste_id = 0, ferdig = false")
        kjørBackfill()

        val forventet = mapOf(korrelasjonsId to LocalDate.parse("2030-01-01"))
        assertEquals(forventet, maksdatoer("SELECT korrelasjonsId AS id, maksdato FROM tbdUtbetaling_Utbetaling"))
        assertEquals(forventet, maksdatoer("SELECT korrelasjons_id AS id, maksdato FROM gjenstående_sykedager"))
    }

    @Test
    fun `leser maksdato fra meldingen før backfillen har fylt raden`() {
        lagreUtbetaling(maksdato = LocalDate.parse("2024-12-11"))
        sql("UPDATE tbdUtbetaling_Utbetaling SET maksdato = NULL")
        sql("UPDATE gjenstående_sykedager SET maksdato = NULL")

        assertEquals(listOf(LocalDate.parse("2024-12-11")), tbdUtbetalingDao.hentUtbetalinger(fødselsnummer).map { it.maksdato })
        assertEquals(LocalDate.parse("2024-12-11"), gjenståendeSykedagerDao.sisteVedtak(Personidentifikator(fødselsnummer))?.maksdato)
    }

    @Test
    fun `hopper over bolken når en annen pod holder på`() {
        val korrelasjonsId = lagreUtbetaling(maksdato = LocalDate.parse("2024-12-11"))
        sql("UPDATE tbdUtbetaling_Utbetaling SET maksdato = NULL")

        sessionOf(dataSource).use { session ->
            session.transaction { tx ->
                tx.run(queryOf("SELECT 1 FROM maksdato_backfill FOR UPDATE").asExecute)
                assertEquals(MaksdatoBackfill.Steg.OPPTATT, MaksdatoBackfill({ dataSource }).nesteBolk())
            }
        }
        assertEquals(mapOf(korrelasjonsId to null), maksdatoer("SELECT korrelasjonsId AS id, maksdato FROM tbdUtbetaling_Utbetaling"))
    }

    private fun lagreUtbetaling(maksdato: LocalDate): UUID {
        val korrelasjonsId = UUID.randomUUID()
        tbdUtbetalingHåndterer.håndter(
            utbetalingUtbetalt(
                korrelasjonsId = korrelasjonsId,
                fødselsnummer = fødselsnummer,
                maksdato = maksdato,
                arbeidsgiverOppdrag = Oppdrag("ARBEID-$korrelasjonsId", listOf(Utbetalingslinje(1.januar, 31.januar, 100.0, 1000, 23000))),
            ),
            LocalDateTime.now(),
        )
        return korrelasjonsId
    }

    private fun kjørBackfill(bolkstørrelse: Int = 5_000) {
        val backfill = MaksdatoBackfill({ dataSource }, bolkstørrelse)
        repeat(100) { if (backfill.nesteBolk() == MaksdatoBackfill.Steg.FERDIG) return }
        error("Backfillen ble ikke ferdig")
    }

    private fun maksdatoer(spørring: String) =
        sessionOf(dataSource).use { session ->
            session.run(queryOf(spørring).map { it.uuid("id") to it.localDateOrNull("maksdato") }.asList).toMap()
        }

    private fun sql(statement: String) = sessionOf(dataSource).use { it.run(queryOf(statement).asUpdate) }
}
