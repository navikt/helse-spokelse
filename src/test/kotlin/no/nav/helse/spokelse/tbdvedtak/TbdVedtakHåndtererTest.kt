package no.nav.helse.spokelse.tbdvedtak

import kotliquery.sessionOf
import no.nav.helse.spokelse.AbstractE2ETest
import no.nav.helse.spokelse.felles.lagConsumerRecord
import no.nav.sykepenger.libs.testing.testdata.lagIdentitetsnummer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.time.LocalDate

internal class TbdVedtakHåndtererTest : AbstractE2ETest() {
    @Test
    fun `lagrer vedtak fattet fra en melding på topicen`() {
        tbdVedtakHåndterer.håndter(lagConsumerRecord(TbdVedtakHåndterer.TOPIC, vedtakFattet(fødselsnummer = FØDSELSNUMMER, skjæringstidspunkt = SKJÆRINGSTIDSPUNKT).toString()))

        val vedtak = sessionOf(dataSource).use { TbdVedtakDao(it).hent(FØDSELSNUMMER) }
        assertEquals(listOf(SKJÆRINGSTIDSPUNKT), vedtak.map { it.skjæringstidspunkt })
    }

    private companion object {
        private val FØDSELSNUMMER = lagIdentitetsnummer()
        private val SKJÆRINGSTIDSPUNKT = LocalDate.parse("2017-12-15")
    }
}
