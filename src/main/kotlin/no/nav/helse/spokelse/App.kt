package no.nav.helse.spokelse

import com.github.navikt.tbd_libs.access_token.TexasClient
import com.github.navikt.tbd_libs.kafka.AivenConfig
import com.github.navikt.tbd_libs.kafka.ConsumerProducerFactory
import com.github.navikt.tbd_libs.naisful.naisApp
import com.github.navikt.tbd_libs.populasjonstilgang.api.PopulasjonstilgangskontrollProvider
import com.github.navikt.tbd_libs.populasjonstilgang.client.PopulasjonstilgangConfig
import com.github.navikt.tbd_libs.populasjonstilgang.client.tilgangsmaskinenClient
import com.github.navikt.tbd_libs.rapids_and_rivers_api.RapidsConnection
import io.ktor.client.*
import io.ktor.client.engine.cio.CIO
import io.ktor.server.application.*
import io.ktor.server.auth.*
import io.ktor.server.auth.jwt.JWTPrincipal
import io.ktor.server.request.header
import io.ktor.server.routing.*
import io.micrometer.core.instrument.Clock
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.prometheusmetrics.PrometheusConfig
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry
import io.prometheus.metrics.model.registry.PrometheusRegistry
import no.nav.helse.rapids_rivers.RapidApplication
import no.nav.helse.spokelse.felles.Infotrygd
import no.nav.helse.spokelse.felles.Konsument.Companion.konsument
import no.nav.helse.spokelse.felles.json
import no.nav.helse.spokelse.felles.sendt
import no.nav.helse.spokelse.gamleutbetalinger.GamleUtbetalingerDao
import no.nav.helse.spokelse.gjenstaendesykedager.GjenståendeSykedager
import no.nav.helse.spokelse.gjenstaendesykedager.GjenståendeSykedagerDao
import no.nav.helse.spokelse.gjenstaendesykedager.SpleisApiClient
import no.nav.helse.spokelse.gjenstaendesykedager.gjenståendeSykedagerApi
import no.nav.helse.spokelse.grunnlag.grunnlagApi
import no.nav.helse.spokelse.infotrygd.NyInformasjonIInfotrygdPåPersonSpleisIkkeKjennerTilRiver
import no.nav.helse.spokelse.infotrygd.NyInformasjonIInfotrygdPåPersonSpleisKjennerTilRiver
import no.nav.helse.spokelse.personoversikt.Personoversikt
import no.nav.helse.spokelse.personoversikt.personoversiktApi
import no.nav.helse.spokelse.tbdutbetaling.HelsesjekkRiver
import no.nav.helse.spokelse.tbdutbetaling.MaksdatoBackfill
import no.nav.helse.spokelse.tbdutbetaling.TbdUtbetalingApi
import no.nav.helse.spokelse.tbdutbetaling.TbdUtbetalingDao
import no.nav.helse.spokelse.tbdutbetaling.TbdUtbetalingHåndterer
import no.nav.helse.spokelse.tbdvedtak.TbdVedtakHåndterer
import no.nav.helse.spokelse.utbetalteperioder.UtbetaltePerioder
import no.nav.helse.spokelse.utbetalteperioder.utbetaltePerioderApi
import org.slf4j.LoggerFactory
import tools.jackson.module.kotlin.jacksonObjectMapper
import java.net.URI

internal fun Map<String, String>.hent(key: String) = get(key) ?: throw IllegalStateException("Mangler config for $key")

fun main() {
    launchApplication(System.getenv())
}

fun launchApplication(env: Map<String, String>) {
    val auth =
        Auth.auth(
            name = "ourissuer",
            clientId = env.getValue("AZURE_APP_CLIENT_ID"),
            discoveryUrl = env.getValue("AZURE_APP_WELL_KNOWN_URL"),
        )

    val dataSource = DataSourceBuilder()

    val gamleUtbetalingerDao = GamleUtbetalingerDao(dataSource::dataSource)
    val tbdUtbetalingDao = TbdUtbetalingDao(dataSource::dataSource)
    val gjenståendeSykedagerDao = GjenståendeSykedagerDao(dataSource::dataSource)

    val aivenFactory = ConsumerProducerFactory(AivenConfig.default)
    val booProducer = aivenFactory.createProducer(withShutdownHook = false)
    val utbetalingVarsel = UtbetalingVarsel(booProducer)

    val tbdUtbetalingApi = TbdUtbetalingApi(tbdUtbetalingDao)
    val httpClient = HttpClient(CIO)
    val accessTokenProvider =
        TexasClient(
            tokenEndpoint = URI(env.hent("NAIS_TOKEN_ENDPOINT")),
            tokenExchangeEndpoint = URI(env.hent("NAIS_TOKEN_EXCHANGE_ENDPOINT")),
        )
    val infotrygd =
        Infotrygd(
            httpClient = httpClient,
            scope = env.hent("INFOTRYGD_SCOPE"),
            accessTokenProvider = accessTokenProvider,
            url = env.hent("INFOTRYGD_URL"),
        )
    val utbetaltePerioder =
        UtbetaltePerioder(
            infotrygd = infotrygd,
            tbdUtbetalingApi = tbdUtbetalingApi,
            gamleUtbetalingerDao = gamleUtbetalingerDao,
        )
    val miljø = Miljø.fra(env)
    val personoversikt = Personoversikt(infotrygd, tbdUtbetalingApi, gamleUtbetalingerDao, dataSource::dataSource)
    val tilgangskontroll = PopulasjonstilgangConfig.fraEnv(env).tilgangsmaskinenClient(accessTokenProvider)
    val meterRegistry = PrometheusMeterRegistry(PrometheusConfig.DEFAULT, PrometheusRegistry.defaultRegistry, Clock.SYSTEM)
    val gjenståendeSykedager =
        GjenståendeSykedager(
            dao = gjenståendeSykedagerDao,
            infotrygdperioder = infotrygd,
            maksdatoberegning =
                SpleisApiClient(
                    httpClient = httpClient,
                    scope = env.hent("SPLEIS_API_SCOPE"),
                    accessTokenProvider = accessTokenProvider,
                    url = env.hent("SPLEIS_API_URL"),
                ),
            meterRegistry = meterRegistry,
        )

    val tbdUtbetalingHåndterer = TbdUtbetalingHåndterer(dataSource::dataSource, tbdUtbetalingDao, gjenståendeSykedagerDao, gamleUtbetalingerDao, utbetalingVarsel)
    val tbdVedtakHåndterer = TbdVedtakHåndterer(dataSource::dataSource)
    val konsumenter =
        listOf(
            aivenFactory.konsument("tbd-utbetaling-spokelse-v1", TbdUtbetalingHåndterer.TOPIC) { tbdUtbetalingHåndterer.håndter(it.json(), it.sendt()) },
            aivenFactory.konsument("tbd-vedtak-spokelse-v1", TbdVedtakHåndterer.TOPIC) { tbdVedtakHåndterer.håndter(it.json()) },
        )
    RapidApplication
        .create(
            env = env,
            meterRegistry = meterRegistry,
            builder = {
                withKtor { preStopHook, rapid ->
                    naisApp(
                        meterRegistry = meterRegistry,
                        objectMapper = jacksonObjectMapper(),
                        applicationLogger = LoggerFactory.getLogger("no.nav.helse.spokelse.App"),
                        callLogger = LoggerFactory.getLogger("no.nav.helse.spokelse.CallLogging"),
                        naisEndpoints = com.github.navikt.tbd_libs.naisful.NaisEndpoints.Default,
                        callIdHeaderName = "x-callId",
                        timersConfig = { call, _ ->
                            this
                                .tag("azp_name", call.principal<JWTPrincipal>()?.get("azp_name") ?: "n/a")
                                // https://github.com/linkerd/polixy/blob/main/DESIGN.md#l5d-client-id-client-id
                                // eksempel: <APP>.<NAMESPACE>.serviceaccount.identity.linkerd.cluster.local
                                .tag("konsument", call.request.header("L5d-Client-Id") ?: "n/a")
                        },
                        mdcEntries =
                            mapOf(
                                "azp_name" to { call: ApplicationCall -> call.principal<JWTPrincipal>()?.get("azp_name") },
                                "konsument" to { call: ApplicationCall -> call.request.header("L5d-Client-Id") },
                            ),
                        aliveCheck = rapid::isReady,
                        readyCheck = rapid::isReady,
                        preStopHook = preStopHook::handlePreStopRequest,
                    ) {
                        spokelse(auth, gamleUtbetalingerDao, tbdUtbetalingApi, utbetaltePerioder, gjenståendeSykedager, meterRegistry, miljø, personoversikt, tilgangskontroll, Auditlogger, env["UTVIKLERGRUPPE"])
                    }
                }
            },
        ).apply {
            registerRivers(tbdUtbetalingDao, utbetalingVarsel, miljø)
            konsumenter.forEach { register(it) }
            // Registreres etter konsumentene, slik at «bø» for meldingen som er i gang, blir sendt før produceren lukkes.
            register(
                object : RapidsConnection.StatusListener {
                    override fun onShutdown(rapidsConnection: RapidsConnection) {
                        booProducer.flush()
                        booProducer.close()
                    }
                },
            )
            register(
                object : RapidsConnection.StatusListener {
                    override fun onStartup(rapidsConnection: RapidsConnection) {
                        dataSource.migrate()
                        MaksdatoBackfill(dataSource::dataSource).startIBakgrunnen()
                    }
                },
            )
        }.start()
}

internal fun RapidsConnection.registerRivers(
    tbdUtbetalingDao: TbdUtbetalingDao,
    utbetalingVarsel: UtbetalingVarsel,
    miljø: Miljø,
) {
    HelsesjekkRiver(this, tbdUtbetalingDao, miljø)
    NyInformasjonIInfotrygdPåPersonSpleisKjennerTilRiver(this, utbetalingVarsel)
    NyInformasjonIInfotrygdPåPersonSpleisIkkeKjennerTilRiver(this, utbetalingVarsel)
}

internal fun Application.spokelse(
    auth: Auth,
    gamleUtbetalingerDao: GamleUtbetalingerDao,
    tbdUtbetalingApi: TbdUtbetalingApi,
    utbetaltePerioder: UtbetaltePerioder,
    gjenståendeSykedager: GjenståendeSykedager,
    meterRegistry: MeterRegistry,
    miljø: Miljø,
    personoversikt: Personoversikt,
    tilgangskontroll: PopulasjonstilgangskontrollProvider,
    auditlogg: Auditlogg,
    utviklergruppe: String? = null,
) {
    utviklergruppe?.let { attributes.put(UtviklergruppeKey, it) }
    attributes.put(MiljøKey, miljø)
    azureAdAppAuthentication(auth)
    openApiDokumentasjon()
    routing {
        authenticate {
            grunnlagApi(gamleUtbetalingerDao, tbdUtbetalingApi)
            utbetaltePerioderApi(utbetaltePerioder)
            gjenståendeSykedagerApi(gjenståendeSykedager, meterRegistry)
            personoversiktApi(personoversikt, tilgangskontroll, auditlogg)
        }
    }
}
