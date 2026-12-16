package SERVICIOS

import CONFIGURACION.HORAS_MAXIMAS_SESION_ENTREVISTA
import CONFIGURACION.LARGO_MAXIMO_RESPUESTA_ENTREVISTA
import CONFIGURACION.METRICAS_VIDEO_MAXIMAS_POR_LOTE
import CONFIGURACION.PREGUNTAS_ENTREVISTA_MAXIMO
import CONFIGURACION.PREGUNTAS_ENTREVISTA_MINIMO
import CONFIGURACION.PREGUNTAS_ENTREVISTA_POR_DEFECTO
import CONFIGURACION.PUNTAJE_MAXIMO_RESPUESTA
import CONFIGURACION.SESIONES_SIN_REPETIR_PREGUNTAS
import CONFIGURACION.TAMANO_PAGINA_ENTREVISTAS_MAXIMO
import CONFIGURACION.TAMANO_PAGINA_ENTREVISTAS_POR_DEFECTO
import CONFIGURACION.VERSION_MODELO_DIVLARA
import ERRORES.ErrorConflicto
import ERRORES.ErrorNoEncontrado
import ERRORES.ErrorValidacion
import MODELOS.GESTOS_OBSERVABLES
import kotlinx.serialization.json.JsonObject
import MODELOS.EstadoSesionEntrevista
import MODELOS.MetricaVideo
import MODELOS.NuevaSesionEntrevista
import MODELOS.PaginaSesionesEntrevista
import MODELOS.PreguntaSesion
import MODELOS.RepositorioMetricaVideo
import MODELOS.RepositorioSesionEntrevista
import MODELOS.RespuestaRegistrada
import MODELOS.ResumenPurgaBiometrica
import MODELOS.ResultadoRegistroRespuestas
import MODELOS.SesionEntrevista
import MODELOS.TipoPregunta
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory
import java.math.BigDecimal
import java.time.Clock
import java.time.Duration
import java.util.UUID

/** Qué entrevista quiere el usuario. Lo que venga en null se completa con su perfil y objetivo. */
data class PedidoEntrevista(
    val cargoId: String? = null,
    val nombreCargo: String? = null,
    val nivel: String? = null,
    val cantidadPreguntas: Int? = null
)

/** Respuesta del usuario a una pregunta de la sesión, sin validar. */
data class RespuestaUsuario(
    val preguntaSesionId: UUID,
    val texto: String? = null,
    val opcionId: String? = null
)

/**
 * Simulación de entrevista: arma la sesión con preguntas del banco, recibe respuestas y métricas
 * de video, y controla los estados en_progreso → finalizada | cancelada.
 * Un usuario solo ve sus propias sesiones (las ajenas responden 404).
 */
class ServicioEntrevista(
    private val sesiones: RepositorioSesionEntrevista,
    private val metricas: RepositorioMetricaVideo,
    private val selector: SelectorPreguntas,
    private val contexto: ResolutorContextoPrueba,
    private val procesador: ProcesadorEntrevistaFinalizada,
    private val tareasSegundoPlano: CoroutineScope,
    private val reloj: Clock = Clock.systemUTC(),
    private val permisoCamara: PermisoCamara = PermisoCamara.SIEMPRE
) {
    private val log = LoggerFactory.getLogger(ServicioEntrevista::class.java)

    /**
     * @param reemplazarEnProgreso true reemplaza la sesión en curso en vez de responder 409
     *   (la app Android rinde la entrevista de una vez y no puede retomarla). La anterior se cancela solo si la
     *   nueva se crea: un 409 preguntas_insuficientes la deja como estaba.
     */
    /**
     * @param soloAbiertas solo sirve preguntas abiertas: la entrevista de vídeo hablada no sabe
     *   responder alternativas y la demo pide 4 serias (2 técnicas + 2 blandas; el mixto reparte
     *   60/40). La app y la API de entrevistas lo piden; los demás llamados conservan la mezcla.
     */
    suspend fun iniciar(usuarioId: UUID, pedido: PedidoEntrevista, reemplazarEnProgreso: Boolean = false, soloAbiertas: Boolean = false): SesionEntrevista {
        val cantidad = pedido.cantidadPreguntas ?: PREGUNTAS_ENTREVISTA_POR_DEFECTO
        if (cantidad !in PREGUNTAS_ENTREVISTA_MINIMO..PREGUNTAS_ENTREVISTA_MAXIMO) {
            throw ErrorValidacion(
                "cantidad_invalida",
                "La entrevista debe tener entre $PREGUNTAS_ENTREVISTA_MINIMO y $PREGUNTAS_ENTREVISTA_MAXIMO preguntas"
            )
        }
        val (cargo, nombreCargo) = contexto.cargo(usuarioId, pedido.cargoId, pedido.nombreCargo)
        val nivel = contexto.nivel(usuarioId, pedido.nivel, cargo)

        val anterior = sesionAReemplazar(usuarioId, reemplazarEnProgreso)

        val recientes = sesiones.preguntasRecientes(usuarioId, SESIONES_SIN_REPETIR_PREGUNTAS)
        val preguntas = selector.seleccionarMixta(
            ContextoSeleccion(cargo, nivel, recientes, tipos = if (soloAbiertas) setOf(TipoPregunta.ABIERTA_TEXTO) else emptySet()),
            cantidad
        )
        if (preguntas.size < PREGUNTAS_ENTREVISTA_MINIMO) {
            throw ErrorConflicto(
                "preguntas_insuficientes",
                "Aún no hay suficientes preguntas aprobadas para $nombreCargo (${nivel.valorBd}); prueba con otro nivel o cargo"
            )
        }
        val nueva = NuevaSesionEntrevista(usuarioId, cargo?.id, nombreCargo, nivel, reloj.instant(), reemplazaA = anterior?.id)
        val creada = sesiones.crear(nueva, preguntas)
        // Otra solicitud pudo finalizarla o cancelarla mientras se elegían las preguntas: se registra solo lo que pasó.
        anterior?.let {
            if (sesiones.buscar(it.id)?.estado == EstadoSesionEntrevista.CANCELADA) {
                log.info("Sesión de entrevista {} cancelada al iniciar {}", it.id, creada.id)
            }
        }
        return creada
    }

    /** La sesión en curso, o null. Una sesión abandonada hace más de 2 h se cancela y no cuenta. */
    suspend fun enProgreso(usuarioId: UUID): SesionEntrevista? {
        val sesion = sesiones.buscarEnProgreso(usuarioId) ?: return null
        if (!estaVencida(sesion)) return sesion
        sesiones.cerrar(sesion.id, EstadoSesionEntrevista.CANCELADA, reloj.instant())
        return null
    }

    suspend fun obtener(usuarioId: UUID, sesionId: UUID): SesionEntrevista =
        buscarPropia(usuarioId, sesionId) ?: throw ErrorNoEncontrado("entrevista_no_encontrada", "La entrevista no existe")

    /** La entrevista si es del usuario; null si no existe o es de otro. */
    suspend fun buscarPropia(usuarioId: UUID, sesionId: UUID): SesionEntrevista? =
        sesiones.buscar(sesionId)?.takeIf { it.usuarioId == usuarioId }

    /** La primera pregunta sin responder, o null si ya respondió todas. */
    suspend fun siguientePregunta(usuarioId: UUID, sesionId: UUID): PreguntaSesion? =
        activa(usuarioId, sesionId).preguntas.firstOrNull { !it.estaRespondida }

    suspend fun responder(usuarioId: UUID, sesionId: UUID, respuesta: RespuestaUsuario): PreguntaSesion =
        responderVarias(usuarioId, sesionId, listOf(respuesta)).preguntas.first { it.id == respuesta.preguntaSesionId }

    /** Guarda varias respuestas a la vez: todas o ninguna. */
    suspend fun responderVarias(usuarioId: UUID, sesionId: UUID, respuestas: List<RespuestaUsuario>): SesionEntrevista {
        if (respuestas.isEmpty()) throw sinRespuestas()
        if (respuestas.map { it.preguntaSesionId }.toSet().size != respuestas.size) {
            throw ErrorValidacion("pregunta_repetida", "Cada pregunta se responde una sola vez")
        }
        val sesion = activa(usuarioId, sesionId)
        val validadas = respuestas.map { respuesta ->
            val pregunta = sesion.preguntas.firstOrNull { it.id == respuesta.preguntaSesionId }
                ?: throw ErrorNoEncontrado("pregunta_no_encontrada", "La pregunta no pertenece a esta entrevista")
            validarRespuesta(pregunta, respuesta)
        }
        when (sesiones.registrarRespuestas(sesionId, validadas, reloj.instant())) {
            ResultadoRegistroRespuestas.REGISTRADAS -> Unit
            ResultadoRegistroRespuestas.SESION_NO_ACTIVA -> throw entrevistaNoActiva()
            ResultadoRegistroRespuestas.YA_RESPONDIDA ->
                throw ErrorConflicto("pregunta_ya_respondida", "Esa pregunta ya fue respondida")
        }
        return obtener(usuarioId, sesionId)
    }

    suspend fun registrarMetricas(usuarioId: UUID, sesionId: UUID, lote: List<MetricaVideo>): Int {
        if (lote.isEmpty() || lote.size > METRICAS_VIDEO_MAXIMAS_POR_LOTE) {
            throw ErrorValidacion("lote_invalido", "Envía entre 1 y $METRICAS_VIDEO_MAXIMAS_POR_LOTE métricas por solicitud")
        }
        lote.forEach(::validarMetrica)
        activa(usuarioId, sesionId)
        // Sin el permiso de cámara no se guarda nada, pero la práctica sigue: responde 0 en vez de un error (D38).
        if (!permisoCamara.permite(usuarioId)) {
            log.info("Métricas de video de la sesión {} descartadas: falta el permiso de cámara", sesionId)
            return 0
        }
        val sanitizadas = lote.map {
            it.copy(
                gestos = soloGestosObservables(it.gestos),
                versionModelo = VERSION_MODELO_DIVLARA
            )
        }
        val insertadas = metricas.insertarLote(sesionId, sanitizadas)
        // Si el permiso se retiró mientras se insertaba, el lote ya se borró: no cuenta (D38).
        return if (permisoCamara.confirmarDespuesDeGuardar(usuarioId)) insertadas else 0
    }

    /** Cierra la sesión y lanza en segundo plano lo que sigue (reporte de feedback, Fase 7). */
    suspend fun finalizar(usuarioId: UUID, sesionId: UUID): SesionEntrevista {
        val sesion = activa(usuarioId, sesionId)
        if (sesion.respondidas == 0) throw sinRespuestas()
        if (!sesiones.cerrar(sesionId, EstadoSesionEntrevista.FINALIZADA, reloj.instant())) throw entrevistaNoActiva()
        val finalizada = obtener(usuarioId, sesionId)
        tareasSegundoPlano.launch {
            try {
                procesador.procesar(finalizada)
            } catch (e: CancellationException) {
                throw e // apagado: no es un error; el reporte queda reintentable (D20)
            } catch (e: Exception) {
                log.error("No se pudo procesar la entrevista finalizada {}", sesionId, e)
            }
        }
        return finalizada
    }

    /** Rendición de una sola vez (app Android): guarda las respuestas y finaliza. */
    suspend fun responderYFinalizar(usuarioId: UUID, sesionId: UUID, respuestas: List<RespuestaUsuario>): SesionEntrevista {
        responderVarias(usuarioId, sesionId, respuestas)
        return finalizar(usuarioId, sesionId)
    }

    suspend fun cancelar(usuarioId: UUID, sesionId: UUID): SesionEntrevista {
        activa(usuarioId, sesionId)
        if (!sesiones.cerrar(sesionId, EstadoSesionEntrevista.CANCELADA, reloj.instant())) throw entrevistaNoActiva()
        return obtener(usuarioId, sesionId)
    }

    /**
     * Derecho de supresión (Art. 17 RGPD): borra lo que salió del video de la entrevista. Solo las propias y ya cerradas:
     * una en curso sigue recibiendo clips y métricas, así que primero hay que finalizarla o cancelarla.
     */
    suspend fun borrarDatosBiometricos(usuarioId: UUID, sesionId: UUID): ResumenPurgaBiometrica {
        val sesion = obtener(usuarioId, sesionId)
        if (sesion.estado == EstadoSesionEntrevista.EN_PROGRESO) {
            throw ErrorConflicto("entrevista_en_curso", "Finaliza o cancela la entrevista antes de borrar sus datos de video")
        }
        val resumen = sesiones.purgarDatosBiometricos(sesionId)
        log.info("Datos de video de la entrevista {} borrados a pedido de su dueño: {}", sesionId, resumen)
        return resumen
    }

    suspend fun historial(usuarioId: UUID, pagina: Int?, tamano: Int?): PaginaSesionesEntrevista {
        val numeroPagina = pagina ?: 1
        val tamanoPagina = tamano ?: TAMANO_PAGINA_ENTREVISTAS_POR_DEFECTO
        if (numeroPagina < 1) throw ErrorValidacion("pagina_invalida", "La página empieza en 1")
        if (tamanoPagina !in 1..TAMANO_PAGINA_ENTREVISTAS_MAXIMO) {
            throw ErrorValidacion("tamano_invalido", "El tamaño de página debe estar entre 1 y $TAMANO_PAGINA_ENTREVISTAS_MAXIMO")
        }
        return sesiones.listarDeUsuario(usuarioId, numeroPagina, tamanoPagina)
    }

    // ---------- Reglas ----------

    /**
     * La sesión en curso que la nueva reemplazará, o null. No la cancela: eso ocurre al crear la nueva, en la misma
     * transacción, para que un error al elegir preguntas no la pierda. Una abandonada hace más de 2 h ya no cuenta
     * (enProgreso la cancela).
     */
    private suspend fun sesionAReemplazar(usuarioId: UUID, reemplazar: Boolean): SesionEntrevista? {
        val anterior = enProgreso(usuarioId) ?: return null
        if (!reemplazar) {
            throw ErrorConflicto(
                "entrevista_en_progreso",
                "Ya tienes una entrevista en curso: termínala o cancélala antes de iniciar otra"
            )
        }
        return anterior
    }

    private fun estaVencida(sesion: SesionEntrevista): Boolean =
        Duration.between(sesion.fechaInicio, reloj.instant()) > Duration.ofHours(HORAS_MAXIMAS_SESION_ENTREVISTA)

    /** La sesión propia y todavía en progreso. */
    private suspend fun activa(usuarioId: UUID, sesionId: UUID): SesionEntrevista {
        val sesion = obtener(usuarioId, sesionId)
        if (sesion.estado != EstadoSesionEntrevista.EN_PROGRESO) throw entrevistaNoActiva()
        return sesion
    }

    private fun validarRespuesta(pregunta: PreguntaSesion, respuesta: RespuestaUsuario): RespuestaRegistrada {
        if (pregunta.tipo == TipoPregunta.OPCION_MULTIPLE) {
            val opcion = pregunta.opciones.firstOrNull { it.id == respuesta.opcionId }
                ?: throw ErrorValidacion("opcion_invalida", "Elige una de las opciones de la pregunta")
            val puntaje = if (opcion.esCorrecta) PUNTAJE_MAXIMO_RESPUESTA else 0
            return RespuestaRegistrada(pregunta.id, null, null, opcion.id, BigDecimal(puntaje))
        }
        // Abiertas y de video se responden con texto (escrito o dictado). No se reciben clips de video (D37, RNF09).
        val texto = respuesta.texto?.trim()?.takeIf { it.isNotEmpty() }
            ?: throw ErrorValidacion("respuesta_requerida", "Escribe tu respuesta")
        if (texto.length > LARGO_MAXIMO_RESPUESTA_ENTREVISTA) {
            throw ErrorValidacion("respuesta_muy_larga", "La respuesta admite hasta $LARGO_MAXIMO_RESPUESTA_ENTREVISTA caracteres")
        }
        // Las respuestas abiertas las evalúa el reporte de feedback (Fase 7).
        return RespuestaRegistrada(pregunta.id, texto, null, null, null)
    }

    private fun validarMetrica(metrica: MetricaVideo) {
        if (metrica.timestampMs < 0) throw ErrorValidacion("metrica_invalida", "timestampMs no puede ser negativo")
        val fueraDeRango = listOfNotNull(metrica.contactoVisual, metrica.postura, metrica.confianza)
            .any { it < BigDecimal.ZERO || it > BigDecimal(PUNTAJE_MAXIMO_RESPUESTA) }
        if (fueraDeRango) throw ErrorValidacion("metrica_fuera_de_rango", "Los puntajes de video van de 0 a 100")
    }

    /** Solo las claves de [GESTOS_OBSERVABLES] (RNF10); null si no queda ninguna. */
    private fun soloGestosObservables(gestos: JsonObject?): JsonObject? =
        gestos?.filterKeys { it in GESTOS_OBSERVABLES || it == MODELOS.GESTO_BRAZOS_CRUZADOS }?.takeIf { it.isNotEmpty() }?.let(::JsonObject)

    private fun entrevistaNoActiva() = ErrorConflicto("entrevista_no_activa", "La entrevista ya fue finalizada o cancelada")
    private fun sinRespuestas() = ErrorValidacion("sin_respuestas", "Responde al menos una pregunta")
}
