package MODELOS

import kotlinx.serialization.json.JsonObject
import ERRORES.ErrorConflicto
import UTILIDADES.SQLSTATE_VALOR_DUPLICADO
import UTILIDADES.transaccion
import org.jetbrains.exposed.exceptions.ExposedSQLException
import org.jetbrains.exposed.sql.ResultRow
import org.jetbrains.exposed.sql.SortOrder
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.SqlExpressionBuilder.inList
import org.jetbrains.exposed.sql.SqlExpressionBuilder.plus
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.avg
import org.jetbrains.exposed.sql.count
import org.jetbrains.exposed.sql.batchInsert
import org.jetbrains.exposed.sql.deleteWhere
import org.jetbrains.exposed.sql.SqlExpressionBuilder.inSubQuery
import org.jetbrains.exposed.sql.insert
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.update
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

enum class ResultadoRegistroRespuestas { REGISTRADAS, SESION_NO_ACTIVA, YA_RESPONDIDA }

interface RepositorioSesionEntrevista {
    /**
     * Crea la sesión con un slot por pregunta (en ese orden) y suma un uso a cada pregunta.
     * Si [NuevaSesionEntrevista.reemplazaA] viene, cancela esa sesión (si sigue en progreso) en la misma transacción:
     * si la nueva no se crea, la anterior sigue en curso.
     * ErrorConflicto("entrevista_en_progreso") si después de eso el usuario aún tiene una sesión en progreso.
     */
    suspend fun crear(nueva: NuevaSesionEntrevista, preguntas: List<Pregunta>): SesionEntrevista

    suspend fun buscar(id: UUID): SesionEntrevista?
    suspend fun buscarEnProgreso(usuarioId: UUID): SesionEntrevista?
    suspend fun listarDeUsuario(usuarioId: UUID, pagina: Int, tamano: Int): PaginaSesionesEntrevista

    /** Guarda todas o ninguna: la sesión debe seguir en progreso y ningún slot puede estar respondido. */
    suspend fun registrarRespuestas(sesionId: UUID, respuestas: List<RespuestaRegistrada>, fecha: Instant): ResultadoRegistroRespuestas

    /** Pasa la sesión de en_progreso a [estado]. false si ya no estaba en progreso. */
    suspend fun cerrar(sesionId: UUID, estado: EstadoSesionEntrevista, fecha: Instant): Boolean

    /** Preguntas del banco que el usuario vio en sus últimas [sesiones] sesiones. */
    suspend fun preguntasRecientes(usuarioId: UUID, sesiones: Int): Set<UUID>

    /** Para el historial de la app: puntaje = alternativas correctas sobre alternativas servidas. */
    suspend fun listarResumenes(usuarioId: UUID, limite: Int): List<ResumenPrueba>

    /**
     * Borrado duro de lo que salió del video de la sesión, en una sola transacción: clips, transcripciones, feedback,
     * métricas y el texto del reporte derivado de ellos. Se conserva la fila de la sesión y los costos de IA del reporte
     * (tope de gasto y cupo de reportes). Es idempotente: repetirlo devuelve ceros.
     */
    suspend fun purgarDatosBiometricos(sesionId: UUID): ResumenPurgaBiometrica
}

/** Cuántos registros se borraron o vaciaron en [RepositorioSesionEntrevista.purgarDatosBiometricos]. */
data class ResumenPurgaBiometrica(
    val clipsBorrados: Int,
    val transcripcionesBorradas: Int,
    val metricasBorradas: Int
)

class RepositorioSesionEntrevistaExposed : RepositorioSesionEntrevista {

    override suspend fun crear(nueva: NuevaSesionEntrevista, preguntas: List<Pregunta>): SesionEntrevista {
        val id = UUID.randomUUID()
        try {
            transaccion {
                // Bloquear al usuario serializa dos "iniciar" simultáneos (en Postgres además lo impide el índice único).
                TablaUsuario.selectAll().where { TablaUsuario.usuarioId eq nueva.usuarioId }.forUpdate().toList()
                nueva.reemplazaA?.let { cerrarSiSigueEnProgreso(it, EstadoSesionEntrevista.CANCELADA, nueva.inicio) }
                if (existeEnProgreso(nueva.usuarioId)) throw entrevistaEnProgreso()
                insertarSesion(id, nueva)
                insertarPreguntas(id, preguntas)
                TablaPregunta.update({ TablaPregunta.preguntaId inList preguntas.map { it.id } }) {
                    it.update(vecesUsada, vecesUsada + 1)
                }
            }
        } catch (e: ExposedSQLException) {
            if (e.sqlState == SQLSTATE_VALOR_DUPLICADO) throw entrevistaEnProgreso()
            throw e
        }
        return buscar(id)!!
    }

    override suspend fun buscar(id: UUID): SesionEntrevista? = transaccion {
        TablaSesionEntrevista.selectAll().where { TablaSesionEntrevista.sesionId eq id }.firstOrNull()?.let(::conPreguntas)
    }

    override suspend fun buscarEnProgreso(usuarioId: UUID): SesionEntrevista? = transaccion {
        TablaSesionEntrevista.selectAll()
            .where { (TablaSesionEntrevista.usuarioId eq usuarioId) and (TablaSesionEntrevista.estado eq EstadoSesionEntrevista.EN_PROGRESO.valorBd) }
            .firstOrNull()?.let(::conPreguntas)
    }

    override suspend fun listarDeUsuario(usuarioId: UUID, pagina: Int, tamano: Int): PaginaSesionesEntrevista = transaccion {
        val consulta = TablaSesionEntrevista.selectAll().where { TablaSesionEntrevista.usuarioId eq usuarioId }
        val total = consulta.count()
        val filas = consulta
            .orderBy(TablaSesionEntrevista.fechaInicio to SortOrder.DESC)
            .limit(tamano, offset = (pagina - 1).toLong() * tamano)
            .toList()
        val conteos = contarPreguntas(filas.map { it[TablaSesionEntrevista.sesionId] })
        val elementos = filas.map { fila ->
            val (total, respondidas) = conteos[fila[TablaSesionEntrevista.sesionId]] ?: (0 to 0)
            ResumenSesionEntrevista(
                id = fila[TablaSesionEntrevista.sesionId],
                cargoId = fila[TablaSesionEntrevista.cargoId],
                cargoObjetivo = fila[TablaSesionEntrevista.cargoObjetivo],
                nivel = nivelDe(fila),
                estado = EstadoSesionEntrevista.desdeBd(fila[TablaSesionEntrevista.estado]),
                fechaInicio = fila[TablaSesionEntrevista.fechaInicio],
                fechaFin = fila[TablaSesionEntrevista.fechaFin],
                totalPreguntas = total,
                respondidas = respondidas
            )
        }
        PaginaSesionesEntrevista(elementos, total, pagina, tamano)
    }

    override suspend fun registrarRespuestas(
        sesionId: UUID,
        respuestas: List<RespuestaRegistrada>,
        fecha: Instant
    ): ResultadoRegistroRespuestas = transaccion {
        // El bloqueo evita que la sesión se finalice o cancele mientras se guardan las respuestas.
        val sesion = TablaSesionEntrevista.selectAll().where { TablaSesionEntrevista.sesionId eq sesionId }.forUpdate().firstOrNull()
        if (sesion == null || sesion[TablaSesionEntrevista.estado] != EstadoSesionEntrevista.EN_PROGRESO.valorBd) {
            return@transaccion ResultadoRegistroRespuestas.SESION_NO_ACTIVA
        }
        val ids = respuestas.map { it.preguntaSesionId }
        val yaRespondidas = TablaSesionPreguntaRespuesta.selectAll()
            .where { (TablaSesionPreguntaRespuesta.respuestaId inList ids) and TablaSesionPreguntaRespuesta.fechaRespuesta.isNotNull() }
            .count()
        if (yaRespondidas > 0) return@transaccion ResultadoRegistroRespuestas.YA_RESPONDIDA

        respuestas.forEach { respuesta ->
            TablaSesionPreguntaRespuesta.update({
                (TablaSesionPreguntaRespuesta.respuestaId eq respuesta.preguntaSesionId) and (TablaSesionPreguntaRespuesta.sesionId eq sesionId)
            }) {
                it[transcripcion] = respuesta.transcripcion
                it[videoClipUrl] = respuesta.videoClipUrl
                it[opcionElegidaId] = respuesta.opcionElegidaId?.let(UUID::fromString)
                it[puntaje] = respuesta.puntaje
                it[fechaRespuesta] = fecha
            }
        }
        ResultadoRegistroRespuestas.REGISTRADAS
    }

    override suspend fun cerrar(sesionId: UUID, estado: EstadoSesionEntrevista, fecha: Instant): Boolean =
        transaccion { cerrarSiSigueEnProgreso(sesionId, estado, fecha) }

    override suspend fun preguntasRecientes(usuarioId: UUID, sesiones: Int): Set<UUID> = transaccion {
        val recientes = TablaSesionEntrevista.select(TablaSesionEntrevista.sesionId)
            .where { TablaSesionEntrevista.usuarioId eq usuarioId }
            .orderBy(TablaSesionEntrevista.fechaInicio to SortOrder.DESC)
            .limit(sesiones)
            .map { it[TablaSesionEntrevista.sesionId] }
        if (recientes.isEmpty()) return@transaccion emptySet()
        TablaSesionPreguntaRespuesta.select(TablaSesionPreguntaRespuesta.preguntaId)
            .where { TablaSesionPreguntaRespuesta.sesionId inList recientes }
            .mapNotNull { it[TablaSesionPreguntaRespuesta.preguntaId] }
            .toSet()
    }

    override suspend fun listarResumenes(usuarioId: UUID, limite: Int): List<ResumenPrueba> = transaccion {
        val filas = TablaSesionEntrevista.selectAll()
            .where { TablaSesionEntrevista.usuarioId eq usuarioId }
            .orderBy(TablaSesionEntrevista.fechaInicio to SortOrder.DESC)
            .limit(limite)
            .toList()
        val alternativas = TablaSesionPreguntaRespuesta
            .select(TablaSesionPreguntaRespuesta.sesionId, TablaSesionPreguntaRespuesta.puntaje)
            .where {
                (TablaSesionPreguntaRespuesta.sesionId inList filas.map { it[TablaSesionEntrevista.sesionId] }) and
                    (TablaSesionPreguntaRespuesta.tipoPregunta eq TipoPregunta.OPCION_MULTIPLE.valorBd)
            }
            .groupBy { it[TablaSesionPreguntaRespuesta.sesionId] }
        filas.map { fila ->
            val id = fila[TablaSesionEntrevista.sesionId]
            val estado = EstadoSesionEntrevista.desdeBd(fila[TablaSesionEntrevista.estado])
            val delaSesion = alternativas[id].orEmpty()
            val correctas = delaSesion.count { (it[TablaSesionPreguntaRespuesta.puntaje] ?: BigDecimal.ZERO) >= BigDecimal(100) }
            ResumenPrueba(
                id = id,
                tipo = "entrevista",
                cargoObjetivo = fila[TablaSesionEntrevista.cargoObjetivo],
                nivel = nivelDe(fila),
                estado = estado.valorBd,
                puntaje = if (estado == EstadoSesionEntrevista.FINALIZADA) correctas else null,
                puntajeTotal = delaSesion.size,
                fechaInicio = fila[TablaSesionEntrevista.fechaInicio],
                fechaFin = fila[TablaSesionEntrevista.fechaFin]
            )
        }
    }

    override suspend fun purgarDatosBiometricos(sesionId: UUID): ResumenPurgaBiometrica = transaccion {
        val delaSesion = TablaSesionPreguntaRespuesta.sesionId eq sesionId
        val clips = TablaSesionPreguntaRespuesta.update({ delaSesion and TablaSesionPreguntaRespuesta.videoClipUrl.isNotNull() }) {
            it[videoClipUrl] = null
        }
        // Lo que la persona dijo (o escribió) sale de la transcripción; el feedback de la IA la cita, así que también se borra.
        val transcripciones = TablaSesionPreguntaRespuesta.update({ delaSesion and TablaSesionPreguntaRespuesta.transcripcion.isNotNull() }) {
            it[transcripcion] = null
            it[feedbackTecnico] = null
            it[feedbackBlando] = null
        }
        // Lo dicho en la llamada (VOZ-4) también es la voz de la persona convertida en texto: se borra con lo demás.
        val transcripcionesLlamada = TablaTranscripcionRespuesta.deleteWhere { TablaTranscripcionRespuesta.sesionId eq sesionId }
        val metricas = TablaMetricaVideo.deleteWhere { TablaMetricaVideo.sesionId eq sesionId }
        // Las predicciones por instante salen del video: se borran con él (no entran en el resumen que ve el cliente).
        TablaPrediccionSimulacion.deleteWhere { TablaPrediccionSimulacion.sesionId eq sesionId }
        vaciarTextoDelReporte(sesionId)
        ResumenPurgaBiometrica(clips, transcripciones + transcripcionesLlamada, metricas)
    }

    // ---------- Apoyo (dentro de una transacción) ----------

    /** El resumen y las listas narrativas se redactaron con la transcripción y el video; los puntajes y el costo se quedan. */
    private fun vaciarTextoDelReporte(sesionId: UUID) {
        TablaReporteEntrevista.update({ TablaReporteEntrevista.sesionId eq sesionId }) {
            it[resumen] = null
            it[fortalezas] = emptyList()
            it[areasMejora] = emptyList()
            it[recomendaciones] = emptyList()
            it[puntajeLenguajeCorporal] = null
        }
        val reportes = TablaReporteEntrevista.select(TablaReporteEntrevista.reporteId)
            .where { TablaReporteEntrevista.sesionId eq sesionId }
        TablaReporteSkillDetalle.update({ TablaReporteSkillDetalle.reporteId inSubQuery reportes }) {
            it[observacion] = null
        }
    }

    private fun cerrarSiSigueEnProgreso(sesionId: UUID, estado: EstadoSesionEntrevista, fecha: Instant): Boolean =
        TablaSesionEntrevista.update({
            (TablaSesionEntrevista.sesionId eq sesionId) and (TablaSesionEntrevista.estado eq EstadoSesionEntrevista.EN_PROGRESO.valorBd)
        }) {
            it[TablaSesionEntrevista.estado] = estado.valorBd
            it[fechaFin] = fecha
        } > 0

    private fun existeEnProgreso(usuarioId: UUID): Boolean =
        TablaSesionEntrevista.selectAll()
            .where { (TablaSesionEntrevista.usuarioId eq usuarioId) and (TablaSesionEntrevista.estado eq EstadoSesionEntrevista.EN_PROGRESO.valorBd) }
            .empty().not()

    private fun insertarSesion(id: UUID, nueva: NuevaSesionEntrevista) {
        TablaSesionEntrevista.insert {
            it[sesionId] = id
            it[usuarioId] = nueva.usuarioId
            it[cargoId] = nueva.cargoId
            it[cargoObjetivo] = nueva.cargoObjetivo
            it[nivelDificultad] = nueva.nivel.valorBd
            it[estado] = EstadoSesionEntrevista.EN_PROGRESO.valorBd
            it[fechaInicio] = nueva.inicio
        }
    }

    private fun insertarPreguntas(sesionId: UUID, preguntas: List<Pregunta>) {
        TablaSesionPreguntaRespuesta.batchInsert(preguntas.withIndex()) { (indice, pregunta) ->
            this[TablaSesionPreguntaRespuesta.respuestaId] = UUID.randomUUID()
            this[TablaSesionPreguntaRespuesta.sesionId] = sesionId
            this[TablaSesionPreguntaRespuesta.preguntaId] = pregunta.id
            this[TablaSesionPreguntaRespuesta.enunciado] = pregunta.enunciado
            this[TablaSesionPreguntaRespuesta.respuestaIdeal] = pregunta.respuestaIdeal
            this[TablaSesionPreguntaRespuesta.rubrica] = pregunta.rubrica ?: RUBRICA_VACIA
            this[TablaSesionPreguntaRespuesta.tipoPregunta] = pregunta.tipo.valorBd
            this[TablaSesionPreguntaRespuesta.categoriaHabilidad] = pregunta.categoria.valorBd
            this[TablaSesionPreguntaRespuesta.skillId] = pregunta.skillId
            this[TablaSesionPreguntaRespuesta.opciones] = pregunta.opciones.map { OpcionSnapshot(it.id.toString(), it.texto, it.esCorrecta, it.explicacion) }
            this[TablaSesionPreguntaRespuesta.orden] = (indice + 1).toShort()
        }
    }

    private fun contarPreguntas(sesiones: List<UUID>): Map<UUID, Pair<Int, Int>> {
        if (sesiones.isEmpty()) return emptyMap()
        return TablaSesionPreguntaRespuesta
            .select(TablaSesionPreguntaRespuesta.sesionId, TablaSesionPreguntaRespuesta.fechaRespuesta)
            .where { TablaSesionPreguntaRespuesta.sesionId inList sesiones }
            .groupBy { it[TablaSesionPreguntaRespuesta.sesionId] }
            .mapValues { (_, filas) -> filas.size to filas.count { it[TablaSesionPreguntaRespuesta.fechaRespuesta] != null } }
    }

    private fun conPreguntas(fila: ResultRow): SesionEntrevista {
        val id = fila[TablaSesionEntrevista.sesionId]
        val preguntas = TablaSesionPreguntaRespuesta.selectAll()
            .where { TablaSesionPreguntaRespuesta.sesionId eq id }
            .orderBy(TablaSesionPreguntaRespuesta.orden to SortOrder.ASC)
            .map { it.aPreguntaSesion() }
        return SesionEntrevista(
            id = id,
            usuarioId = fila[TablaSesionEntrevista.usuarioId],
            cargoId = fila[TablaSesionEntrevista.cargoId],
            cargoObjetivo = fila[TablaSesionEntrevista.cargoObjetivo],
            nivel = nivelDe(fila),
            estado = EstadoSesionEntrevista.desdeBd(fila[TablaSesionEntrevista.estado]),
            fechaInicio = fila[TablaSesionEntrevista.fechaInicio],
            fechaFin = fila[TablaSesionEntrevista.fechaFin],
            preguntas = preguntas
        )
    }

    private fun nivelDe(fila: ResultRow) =
        NivelExperiencia.desdeBd(fila[TablaSesionEntrevista.nivelDificultad]) ?: error("nivel_dificultad desconocido")

    private fun ResultRow.aPreguntaSesion() = PreguntaSesion(
        id = this[TablaSesionPreguntaRespuesta.respuestaId],
        preguntaId = this[TablaSesionPreguntaRespuesta.preguntaId],
        orden = this[TablaSesionPreguntaRespuesta.orden].toInt(),
        enunciado = this[TablaSesionPreguntaRespuesta.enunciado],
        respuestaIdeal = this[TablaSesionPreguntaRespuesta.respuestaIdeal],
        rubrica = this[TablaSesionPreguntaRespuesta.rubrica],
        // Filas anteriores a la migración 016 no tienen snapshot de tipo: eran preguntas abiertas.
        tipo = this[TablaSesionPreguntaRespuesta.tipoPregunta]?.let(TipoPregunta::desdeBd) ?: TipoPregunta.ABIERTA_TEXTO,
        categoria = this[TablaSesionPreguntaRespuesta.categoriaHabilidad]?.let(CategoriaHabilidad::desdeBd) ?: CategoriaHabilidad.TECNICA,
        skillId = this[TablaSesionPreguntaRespuesta.skillId],
        opciones = this[TablaSesionPreguntaRespuesta.opciones].orEmpty(),
        transcripcion = this[TablaSesionPreguntaRespuesta.transcripcion],
        videoClipUrl = this[TablaSesionPreguntaRespuesta.videoClipUrl],
        opcionElegidaId = this[TablaSesionPreguntaRespuesta.opcionElegidaId]?.toString(),
        puntaje = this[TablaSesionPreguntaRespuesta.puntaje],
        fechaRespuesta = this[TablaSesionPreguntaRespuesta.fechaRespuesta],
        feedback = this[TablaSesionPreguntaRespuesta.feedbackTecnico] ?: this[TablaSesionPreguntaRespuesta.feedbackBlando]
    )

    private fun entrevistaEnProgreso() =
        ErrorConflicto("entrevista_en_progreso", "Ya tienes una entrevista en curso: termínala o cancélala antes de iniciar otra")
}

interface RepositorioMetricaVideo {
    /** Inserta el lote completo en una sola operación. Devuelve cuántas filas guardó. */
    /**
     * Guarda el lote y devuelve cuántas métricas eran nuevas. Es idempotente: una métrica con un timestampMs que la
     * sesión ya tiene (un lote reenviado) se ignora, y dentro del lote vale la primera de cada timestampMs (D21).
     */
    suspend fun insertarLote(sesionId: UUID, metricas: List<MetricaVideo>): Int

    /** Promedios de la sesión calculados en la BD (una entrevista puede tener miles de filas). null si no hay métricas. */
    suspend fun resumir(sesionId: UUID): ResumenMetricasVideo?

    /** Las ventanas crudas de la sesión ordenadas por tiempo (para el informe corporal detallado). */
    suspend fun listarVentanas(sesionId: UUID): List<MetricaVideo>
}

data class ResumenMetricasVideo(
    val cantidad: Long,
    val contactoVisual: BigDecimal?,
    val postura: BigDecimal?,
    val confianza: BigDecimal?
)

class RepositorioMetricaVideoExposed : RepositorioMetricaVideo {
    override suspend fun insertarLote(sesionId: UUID, metricas: List<MetricaVideo>): Int {
        val unicas = metricas.distinctBy { it.timestampMs }
        return try {
            insertarNuevas(sesionId, unicas)
        } catch (e: ExposedSQLException) {
            // Otro envío del mismo lote entró entre la lectura y la inserción: se reintenta una vez y ya se filtra.
            if (e.sqlState != SQLSTATE_VALOR_DUPLICADO) throw e
            insertarNuevas(sesionId, unicas)
        }
    }

    private suspend fun insertarNuevas(sesionId: UUID, metricas: List<MetricaVideo>): Int = transaccion {
        val existentes = TablaMetricaVideo.select(TablaMetricaVideo.timestampMs)
            .where { (TablaMetricaVideo.sesionId eq sesionId) and (TablaMetricaVideo.timestampMs inList metricas.map { it.timestampMs }) }
            .mapTo(HashSet()) { it[TablaMetricaVideo.timestampMs] }
        val nuevas = metricas.filterNot { it.timestampMs in existentes }
        if (nuevas.isEmpty()) return@transaccion 0
        TablaMetricaVideo.batchInsert(nuevas, shouldReturnGeneratedValues = false) { metrica ->
            this[TablaMetricaVideo.metricaId] = UUID.randomUUID()
            this[TablaMetricaVideo.sesionId] = sesionId
            this[TablaMetricaVideo.timestampMs] = metrica.timestampMs
            this[TablaMetricaVideo.contactoVisual] = metrica.contactoVisual
            this[TablaMetricaVideo.postura] = metrica.postura
            this[TablaMetricaVideo.confianza] = metrica.confianza
            this[TablaMetricaVideo.gestos] = metrica.gestos
            this[TablaMetricaVideo.versionModelo] = metrica.versionModelo
        }
        nuevas.size
    }

    override suspend fun listarVentanas(sesionId: UUID): List<MetricaVideo> = transaccion {
        TablaMetricaVideo.selectAll()
            .where { TablaMetricaVideo.sesionId eq sesionId }
            .orderBy(TablaMetricaVideo.timestampMs)
            .map {
                MetricaVideo(
                    it[TablaMetricaVideo.timestampMs], it[TablaMetricaVideo.contactoVisual], it[TablaMetricaVideo.postura],
                    it[TablaMetricaVideo.confianza], it[TablaMetricaVideo.gestos], it[TablaMetricaVideo.versionModelo]
                )
            }
    }

    override suspend fun resumir(sesionId: UUID): ResumenMetricasVideo? = transaccion {
        val contacto = TablaMetricaVideo.contactoVisual.avg()
        val postura = TablaMetricaVideo.postura.avg()
        val confianza = TablaMetricaVideo.confianza.avg()
        val cantidad = TablaMetricaVideo.metricaId.count()
        val fila = TablaMetricaVideo.select(cantidad, contacto, postura, confianza)
            .where { TablaMetricaVideo.sesionId eq sesionId }
            .single()
        if (fila[cantidad] == 0L) return@transaccion null
        ResumenMetricasVideo(fila[cantidad], fila[contacto], fila[postura], fila[confianza])
    }
}

/** Una pregunta sin rúbrica se guarda como objeto vacío: NULL queda solo para las filas anteriores a la migración 022. */
private val RUBRICA_VACIA = JsonObject(emptyMap())
