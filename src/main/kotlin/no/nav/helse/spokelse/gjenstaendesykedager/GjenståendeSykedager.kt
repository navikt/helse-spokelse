package no.nav.helse.spokelse.gjenstaendesykedager

import io.micrometer.core.instrument.MeterRegistry
import kotlinx.coroutines.CancellationException
import no.nav.helse.spokelse.felles.Infotrygdperiode
import no.nav.helse.spokelse.felles.Personidentifikator
import no.nav.helse.spokelse.felles.ukedager
import no.nav.sykepenger.libs.logging.navngittLogger
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

private val logger = navngittLogger("no.nav.helse.spokelse.gjenstaendesykedager.GjenståendeSykedager")

internal enum class Grunnlag {
    VEDTAK_I_NY_LØSNING,
    MAKSDATO_I_INFOTRYGD,
    MANGLER_MAKSDATO_I_INFOTRYGD,
    INGEN_SYKEPENGER_SISTE_26_UKER,
}

internal class GjenståendeSykedager(
    private val dao: GjenståendeSykedagerDao,
    private val infotrygdperioder: Infotrygdperioder,
    private val maksdatoberegning: Maksdatoberegning,
    private val meterRegistry: MeterRegistry,
    private val idag: () -> LocalDate = { LocalDate.now(ZoneId.of("Europe/Oslo")) },
) {
    @ConsistentCopyVisibility
    internal data class Resultat private constructor(
        val grunnlag: Grunnlag,
        val gjenståendeDager: Int?,
        val vurdertTilOgMed: LocalDate?,
        val maksdato: LocalDate?,
    ) {
        internal companion object {
            internal fun vedtakINyLøsning(
                gjenståendeDager: Int,
                vurdertTilOgMed: LocalDate,
                maksdato: LocalDate,
            ) = Resultat(Grunnlag.VEDTAK_I_NY_LØSNING, gjenståendeDager, vurdertTilOgMed, maksdato)

            internal fun maksdatoIInfotrygd(
                gjenståendeDager: Int,
                vurdertTilOgMed: LocalDate,
                maksdato: LocalDate,
            ) = Resultat(Grunnlag.MAKSDATO_I_INFOTRYGD, gjenståendeDager, vurdertTilOgMed, maksdato)

            internal val manglerMaksdatoIInfotrygd = Resultat(Grunnlag.MANGLER_MAKSDATO_I_INFOTRYGD, null, null, null)
            internal val ingenSykepengerSiste26Uker = Resultat(Grunnlag.INGEN_SYKEPENGER_SISTE_26_UKER, null, null, null)
        }
    }

    private data class Sammenligning(
        val utfall: Utfall,
        val maksdatoFraSpleis: LocalDate,
        val maksdatoIInfotrygd: LocalDate?,
        val avvikIUkedager: Int?,
    ) {
        enum class Utfall {
            LIK,
            ULIK,
            MANGLER_MAKSDATO,
        }
    }

    internal suspend fun hent(personidentifikator: Personidentifikator): Resultat {
        val sisteVedtak = dao.sisteVedtak(personidentifikator)
        val perioderIInfotrygd = infotrygdperioder.hentAllePeriodetyper(personidentifikator, INFOTRYGD_FOM, idag())
        val utbetalingerIInfotrygd = perioderIInfotrygd.filter { it.erUtbetaling }
        val sisteUtbetaling = utbetalingerIInfotrygd.maxByOrNull { it.tom }

        val sisteDagMedSykepenger = listOfNotNull(sisteVedtak?.vurdertTilOgMed, sisteUtbetaling?.tom).maxOrNull()
        if (sisteDagMedSykepenger == null || harNyRett(sisteDagMedSykepenger)) return Resultat.ingenSykepengerSiste26Uker

        if (sisteVedtak == null) return maksdatoIInfotrygd(checkNotNull(sisteUtbetaling))
        if (sisteUtbetaling == null || sisteUtbetaling.tom <= sisteVedtak.vurdertTilOgMed) {
            return Resultat.vedtakINyLøsning(sisteVedtak.gjenståendeDager, sisteVedtak.vurdertTilOgMed, sisteVedtak.maksdato)
        }
        sammenlignMedSpleisApi(personidentifikator, perioderIInfotrygd, sisteUtbetaling)
        return maksdatoIInfotrygd(sisteUtbetaling)
    }

    private suspend fun sammenlignMedSpleisApi(
        personidentifikator: Personidentifikator,
        perioderIInfotrygd: List<Infotrygdperiode>,
        sisteUtbetaling: Infotrygdperiode,
    ) {
        val beregning =
            try {
                maksdatoberegning.beregnGjenståendeSykedager(
                    personidentifikator,
                    perioderIInfotrygd,
                    sisteUtbetaling.maksSykepengedagerTilSpleis(),
                )
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                return logger.error(
                    "Klarte ikke sammenligne Infotrygds maksdato med beregningen fra spleis-api",
                    exception,
                    "fødselsnummer" to personidentifikator.toString(),
                )
            }
        val sammenligning = sammenlign(beregning.maksdato, sisteUtbetaling.maksdato)
        meterRegistry
            .counter("gjenstaende_sykedager_sammenligning_med_infotrygd", "utfall", sammenligning.utfall.name)
            .increment()
        logger.info(
            "Sammenligner maksdatoen fra spleis-api med Infotrygds maksdato",
            "fødselsnummer" to personidentifikator.toString(),
            "sammenligningMedInfotrygd" to sammenligning.utfall.name,
            "maksdatoFraSpleis" to sammenligning.maksdatoFraSpleis.toString(),
            "maksdatoIInfotrygd" to sammenligning.maksdatoIInfotrygd?.toString(),
            "avvikIUkedager" to sammenligning.avvikIUkedager?.toString(),
        )
    }

    private fun sammenlign(
        maksdatoFraSpleis: LocalDate,
        maksdatoIInfotrygd: LocalDate?,
    ): Sammenligning {
        if (maksdatoIInfotrygd == null) return Sammenligning(Sammenligning.Utfall.MANGLER_MAKSDATO, maksdatoFraSpleis, null, null)
        val utfall = if (maksdatoIInfotrygd == maksdatoFraSpleis) Sammenligning.Utfall.LIK else Sammenligning.Utfall.ULIK
        return Sammenligning(utfall, maksdatoFraSpleis, maksdatoIInfotrygd, ukedagerMellom(maksdatoFraSpleis, maksdatoIInfotrygd))
    }

    // Minst 182 dager fra dagen etter siste dag med sykepenger til og med i dag.
    private fun harNyRett(sisteDagMedSykepenger: LocalDate) = ChronoUnit.DAYS.between(sisteDagMedSykepenger, idag()) >= TILSTREKKELIG_OPPHOLD_I_DAGER

    private fun maksdatoIInfotrygd(sisteUtbetaling: Infotrygdperiode): Resultat {
        val maksdato = sisteUtbetaling.maksdato ?: return Resultat.manglerMaksdatoIInfotrygd
        val vurdertTilOgMed = sisteUtbetaling.tom
        return Resultat.maksdatoIInfotrygd(
            gjenståendeDager = ukedager(fom = vurdertTilOgMed.plusDays(1), tom = maksdato),
            vurdertTilOgMed = vurdertTilOgMed,
            maksdato = maksdato,
        )
    }

    private companion object {
        // Infotrygd setter 60 (fylt 67 år) eller 0 (fylt 70 år) i stedet for antallet etter § 8-12 når personen har fylt
        // alderen ved starten av sykmeldingsperioden (§ 8-51). Spleis regner ut aldersgrensene selv fra fødselsdatoen,
        // så da bruker vi 248.
        private val ALDERSGRENSER_I_INFOTRYGD = setOf(0, 60)
        private const val MAKS_SYKEPENGEDAGER_FOR_ARBEIDSTAKERE = 248

        private fun Infotrygdperiode.maksSykepengedagerTilSpleis(): Int {
            val maksSykepengedager = checkNotNull(maksSykepengedager) { "Siste utbetaling i Infotrygd mangler maksSykepengedager" }
            return if (maksSykepengedager in ALDERSGRENSER_I_INFOTRYGD) MAKS_SYKEPENGEDAGER_FOR_ARBEIDSTAKERE else maksSykepengedager
        }

        private val INFOTRYGD_FOM = LocalDate.of(2000, 1, 1)

        // 26 uker, som TILSTREKKELIG_OPPHOLD_I_SYKEDAGER i maksdatoberegningen i spleis.
        private const val TILSTREKKELIG_OPPHOLD_I_DAGER = 182

        // Negativt når til er før fra.
        private fun ukedagerMellom(
            fra: LocalDate,
            til: LocalDate,
        ): Int = if (til >= fra) ukedager(fra.plusDays(1), til) else -ukedager(til.plusDays(1), fra)
    }
}
