package no.nav.helse.spokelse.tbdutbetaling

import com.github.navikt.tbd_libs.rapids_and_rivers.asLocalDate
import tools.jackson.databind.JsonNode
import java.time.LocalDateTime

internal class Melding(
    private val melding: String,
    internal val meldingSendt: LocalDateTime,
    internal val type: String,
    internal val fødselsnummer: String,
) {
    internal constructor(jsonNode: JsonNode, meldingSendt: LocalDateTime) : this(jsonNode.toString(), meldingSendt, jsonNode.event, jsonNode.fødselsnummer)

    override fun toString() = melding

    internal companion object {
        internal fun JsonNode.melding(meldingSendt: LocalDateTime) = Melding(this, meldingSendt)

        internal val JsonNode.event get() = path("event").asString()
        internal val JsonNode.fødselsnummer get() = get("fødselsnummer").asString()
        internal val JsonNode.erUtbetaling get() = event == "utbetaling_utbetalt"
        internal val JsonNode.erAnnullering get() = event == "utbetaling_annullert"
        internal val JsonNode.erUtbetalingUtenUtbetaling get() = event == "utbetaling_uten_utbetaling"
        internal val JsonNode.maksdato get() = path("foreløpigBeregnetSluttPåSykepenger").asLocalDate()
    }
}
