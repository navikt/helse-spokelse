package no.nav.helse.spokelse.tbdutbetaling

import kotliquery.TransactionalSession
import kotliquery.queryOf
import kotliquery.sessionOf
import no.nav.sykepenger.libs.logging.loggError
import no.nav.sykepenger.libs.logging.loggInfo
import java.time.Duration
import javax.sql.DataSource
import kotlin.concurrent.thread

/**
 * Fyller maksdato i tbdUtbetaling_Utbetaling og gjenstående_sykedager fra meldingen raden ble lagret fra, i bolker etter id i tbdUtbetaling_Melding.
 * Hver bolk er én transaksjon som låser fremdriftsraden med SKIP LOCKED, så flere poder kan kjøre samtidig uten å gjøre samme jobb,
 * og jobben fortsetter der den slapp etter en restart. Rader som allerede har maksdato, endres ikke.
 * Fjernes når den er ferdig i prod, og da blir kolonnene NOT NULL.
 */
internal class MaksdatoBackfill(
    private val dataSource: () -> DataSource,
    private val bolkstørrelse: Int = 5_000,
    private val pauseMellomBolker: Duration = Duration.ofMillis(100),
    private val pauseNårOpptatt: Duration = Duration.ofSeconds(30),
    private val pauseEtterFeil: Duration = Duration.ofMinutes(1),
) {
    internal enum class Steg { FREMGANG, OPPTATT, FERDIG }

    internal fun startIBakgrunnen() {
        thread(isDaemon = true, name = "maksdato-backfill") { kjør() }
    }

    private fun kjør() {
        while (true) {
            val pause =
                try {
                    when (nesteBolk()) {
                        Steg.FERDIG -> return
                        Steg.OPPTATT -> pauseNårOpptatt
                        Steg.FREMGANG -> pauseMellomBolker
                    }
                } catch (e: Exception) {
                    loggError("Backfill av maksdato feilet, prøver igjen om ${pauseEtterFeil.toSeconds()}s", e)
                    pauseEtterFeil
                }
            Thread.sleep(pause)
        }
    }

    internal fun nesteBolk(): Steg =
        sessionOf(dataSource()).use { session ->
            session.transaction { tx ->
                val (ferdig, sisteId) =
                    tx.run(
                        queryOf("SELECT ferdig, siste_id FROM maksdato_backfill FOR UPDATE SKIP LOCKED")
                            .map { it.boolean("ferdig") to it.long("siste_id") }
                            .asSingle,
                    ) ?: return@transaction Steg.OPPTATT
                if (ferdig) return@transaction Steg.FERDIG

                val maksId = tx.run(queryOf("SELECT COALESCE(MAX(id), 0) AS maks FROM tbdUtbetaling_Melding").map { it.long("maks") }.asSingle)!!
                if (sisteId >= maksId) {
                    tx.oppdaterFremdrift(ferdig = true, sisteId = sisteId)
                    loggInfo("Backfill av maksdato er ferdig")
                    return@transaction Steg.FERDIG
                }

                val tilId = minOf(sisteId + bolkstørrelse, maksId)
                val parametre = mapOf("fra" to sisteId, "til" to tilId)
                val utbetalinger = tx.run(queryOf(FYLL_UTBETALINGER, parametre).asUpdate)
                val vedtak = tx.run(queryOf(FYLL_GJENSTÅENDE_SYKEDAGER, parametre).asUpdate)
                tx.oppdaterFremdrift(ferdig = false, sisteId = tilId)
                loggInfo("Backfill av maksdato: til id $tilId av $maksId, $utbetalinger utbetalinger og $vedtak vedtak fylt")
                Steg.FREMGANG
            }
        }

    private fun TransactionalSession.oppdaterFremdrift(
        ferdig: Boolean,
        sisteId: Long,
    ) {
        run(queryOf("UPDATE maksdato_backfill SET ferdig = :ferdig, siste_id = :sisteId", mapOf("ferdig" to ferdig, "sisteId" to sisteId)).asUpdate)
    }

    private companion object {
        //language="PostgreSQL"
        private const val FYLL_UTBETALINGER = """
            UPDATE tbdUtbetaling_Utbetaling u
            SET maksdato = CAST(t.melding ->> 'foreløpigBeregnetSluttPåSykepenger' AS DATE)
            FROM tbdUtbetaling_Melding t
            WHERE t.id > :fra AND t.id <= :til
            AND u.kilde = t.id
            AND u.maksdato IS NULL
        """

        //language="PostgreSQL"
        private const val FYLL_GJENSTÅENDE_SYKEDAGER = """
            UPDATE gjenstående_sykedager g
            SET maksdato = CAST(t.melding ->> 'foreløpigBeregnetSluttPåSykepenger' AS DATE)
            FROM tbdUtbetaling_Melding t
            WHERE t.id > :fra AND t.id <= :til
            AND g.kilde = t.id
            AND g.maksdato IS NULL
        """
    }
}
