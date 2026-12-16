package MODELOS

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

enum class EstadoReporte(val valorBd: String) {
    GENERANDO("generando"),
    LISTO("listo"),
    ERROR("error");

    companion object {
        fun desdeBd(valor: String): EstadoReporte = entries.first { it.valorBd == valor }
    }
}

/** Con qué se corrigieron las respuestas abiertas. */
enum class ModoEvaluacion(val valorBd: String) {
    FREEMIUM("freemium"),
    IA("ia");

    companion object {
        fun desdeBd(valor: String): ModoEvaluacion = entries.firstOrNull { it.valorBd == valor } ?: FREEMIUM
    }
}

/** Skill del cargo que conviene reforzar (reporte_entrevista.recomendaciones_skills). */
@Serializable
data class RecomendacionSkill(
    @SerialName("skill_id") val skillId: String,
    val nombre: String,
    /** Puntaje 0-100 en esta entrevista */
    val puntaje: Double,
    @SerialName("nivel_requerido") val nivelRequerido: String? = null,
    /** alta | media */
    val prioridad: String
)

/** Una fila del radar: cómo le fue en una skill (o en un grupo general) en la entrevista. */
data class DetalleSkillReporte(
    val skillId: UUID?,
    val nombre: String,
    val categoria: CategoriaHabilidad,
    /** 0-100 */
    val puntaje: BigDecimal,
    val nivelEvaluado: NivelExperiencia?,
    val observacion: String?,
    val preguntasRespondidas: Int
)

/** Corrección de una respuesta abierta de la entrevista (va a sesion_pregunta_respuesta). */
data class EvaluacionPreguntaSesion(
    val preguntaSesionId: UUID,
    val categoria: CategoriaHabilidad,
    /** 0-100 */
    val puntaje: BigDecimal,
    val observacion: String,
    val mejoras: List<String>,
    val modo: ModoEvaluacion,
    val evidencia: String? = null
)

/** Uso del LLM al generar un reporte (null si se usó el motor freemium). */
data class UsoLlm(
    val modelo: String,
    val tokensEntrada: Int?,
    val tokensSalida: Int?,
    val costoUsd: Double
)

/** Todo lo que produce la generación, listo para guardar de una vez. */
data class ResultadoReporte(
    val puntajeGlobal: BigDecimal,
    val puntajeTecnico: BigDecimal,
    val puntajeBlando: BigDecimal,
    /** null si no se midió (sin video o sin evidencia suficiente). */
    val puntajeLenguajeCorporal: BigDecimal?,
    val fortalezas: List<String>,
    val areasMejora: List<String>,
    val recomendaciones: List<RecomendacionSkill>,
    val resumen: String,
    val modo: ModoEvaluacion,
    val uso: UsoLlm?,
    val detalles: List<DetalleSkillReporte>,
    val evaluaciones: List<EvaluacionPreguntaSesion>,
    val fecha: Instant,
    val planEstudio: List<String> = emptyList(),
    /** null si no hubo métricas de video. */
    val detalleCorporal: DetalleCorporalDto? = null,
    val planEstudioDetallado: List<PasoPlanDto> = emptyList(),
    /** Motivo por el que se usó evaluación estándar en vez de IA (null si se usó IA). Va al final para no desplazar call sites posicionales. */
    val motivoEvaluacion: String? = null
)

/** Episodios de una conducta (mirada fuera, toque en la cara, brazos cruzados) durante el video. */
@Serializable
data class EpisodiosConductaDto(
    val cantidad: Int = 0,
    val tiempoTotalSeg: Double = 0.0,
    val duracionMaximaSeg: Double = 0.0,
    val porcentajeTiempo: Double? = null,
    /**
     * Cada activación con su tramo, en segundos desde el inicio de las ventanas analizadas: es lo que
     * alimenta la línea de tiempo del feedback. Vacío en informes guardados antes de existir.
     */
    val tramos: List<TramoEpisodioDto> = emptyList()
)

/** Un tramo de actividad: de qué segundo a qué segundo se mantuvo encendida la conducta. */
@Serializable
data class TramoEpisodioDto(
    val inicioSeg: Double = 0.0,
    val finSeg: Double = 0.0
)

/** Informe corporal detallado calculado de las ventanas de video (0-100 los promedios). */
@Serializable
data class DetalleCorporalDto(
    val duracionAnalizadaSeg: Double = 0.0,
    val rostroVisiblePct: Double? = null,
    val contactoVisualPromedio: Double? = null,
    val posturaPromedio: Double? = null,
    val gesticulacionPromedio: Double? = null,
    val desviosMirada: EpisodiosConductaDto? = null,
    val toquesCara: EpisodiosConductaDto? = null,
    val brazosCruzados: EpisodiosConductaDto? = null,
    val observaciones: List<String> = emptyList()
)

/** Un paso del plan de estudio detallado (6-8 pasos). */
@Serializable
data class PasoPlanDto(
    val titulo: String,
    val detalle: String? = null,
    val recursos: List<String> = emptyList()
)

data class ReporteEntrevista(
    val id: UUID,
    val sesionId: UUID,
    val estado: EstadoReporte,
    val puntajeGlobal: BigDecimal,
    val puntajeTecnico: BigDecimal,
    val puntajeBlando: BigDecimal,
    /** null si no se midió (sin video o sin evidencia suficiente). */
    val puntajeLenguajeCorporal: BigDecimal?,
    val fortalezas: List<String>,
    val areasMejora: List<String>,
    val recomendaciones: List<RecomendacionSkill>,
    val resumen: String?,
    val planEstudio: List<String> = emptyList(),
    val detalleCorporal: DetalleCorporalDto? = null,
    val planEstudioDetallado: List<PasoPlanDto> = emptyList(),
    val errorDetalle: String?,
    val modo: ModoEvaluacion,
    val uso: UsoLlm?,
    val intentos: Int,
    val detalles: List<DetalleSkillReporte>,
    val fecha: Instant,
    /** Motivo por el que se usó evaluación estándar en vez de IA (null si se usó IA). Va al final para no desplazar call sites posicionales. */
    val motivoEvaluacion: String? = null,
    val coberturaPct: Double? = null
)

/** Para el historial: el reporte con los datos de su entrevista. */
data class ResumenReporte(
    val sesionId: UUID,
    val cargoObjetivo: String,
    val nivel: NivelExperiencia,
    val fechaEntrevista: Instant,
    val estado: EstadoReporte,
    val puntajeGlobal: BigDecimal,
    val fecha: Instant
)

/** Un punto de la evolución de una skill: el puntaje que sacó en una entrevista. */
data class PuntoProgresoSkill(
    val skillId: UUID,
    val sesionId: UUID,
    val puntaje: BigDecimal,
    val fecha: Instant
)
