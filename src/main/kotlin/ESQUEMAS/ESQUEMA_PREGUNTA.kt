package ESQUEMAS

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

// ---------- Administración del banco de preguntas ----------

@Serializable
data class SolicitudOpcion(
    val texto: String,
    val esCorrecta: Boolean = false,
    val explicacion: String? = null
)

/** Crear o editar una pregunta. Para opcion_multiple: entre 2 y 6 opciones y exactamente una correcta. */
@Serializable
data class SolicitudPregunta(
    val skillId: String? = null,
    val cargoId: String? = null,
    val tipo: String,
    val categoria: String,
    val nivel: String,
    val enunciado: String,
    val respuestaIdeal: String? = null,
    val rubrica: JsonObject? = null,
    val opciones: List<SolicitudOpcion> = emptyList()
)

@Serializable
data class SolicitudRechazo(
    val motivo: String
)

@Serializable
data class RespuestaOpcion(
    val id: String,
    val texto: String,
    val esCorrecta: Boolean,
    val explicacion: String?,
    val orden: Int
)

@Serializable
data class RespuestaPregunta(
    val id: String,
    val skillId: String?,
    val cargoId: String?,
    val tipo: String,
    val categoria: String,
    val nivel: String,
    val enunciado: String,
    val respuestaIdeal: String?,
    val rubrica: JsonObject?,
    val generadaPorIa: Boolean,
    val estado: String,
    val motivoRechazo: String?,
    val vecesUsada: Int,
    val fechaCreacion: String,
    val opciones: List<RespuestaOpcion>,
    /** Preguntas del banco parecidas a esta (D37). Solo se llena al crear, editar y aprobar; en lo demás va vacía. */
    val similares: List<RespuestaPreguntaSimilar>
)

/** [id] y [estado] son null cuando lo parecido es otra pregunta del mismo lote, que aún no está en el banco. */
@Serializable
data class RespuestaPreguntaSimilar(
    val id: String?,
    val enunciado: String,
    val estado: String?,
    val similitud: Double
)

@Serializable
data class RespuestaPreguntaDescartada(
    val enunciado: String,
    @SerialName("similar_a") val similarA: RespuestaPreguntaSimilar
)

@Serializable
data class RespuestaSimilaresDePregunta(
    @SerialName("pregunta_id") val preguntaId: String,
    val umbral: Double,
    val similares: List<RespuestaPreguntaSimilar>
)

@Serializable
data class RespuestaPreguntaEnGrupo(val id: String, val enunciado: String, val estado: String, val vecesUsada: Int)

@Serializable
data class RespuestaGrupoSimilares(val preguntas: List<RespuestaPreguntaEnGrupo>, val similitudMaxima: Double)

@Serializable
data class RespuestaPaginaPreguntas(
    val elementos: List<RespuestaPregunta>,
    val total: Long,
    val pagina: Int,
    val tamano: Int
)

// ---------- Lectura para usuarios: sin respuesta ideal ni opción correcta ----------

@Serializable
data class RespuestaOpcionPublica(
    val id: String,
    val texto: String,
    val orden: Int
)

@Serializable
data class RespuestaPreguntaPublica(
    val id: String,
    val tipo: String,
    val categoria: String,
    val nivel: String,
    val enunciado: String,
    val opciones: List<RespuestaOpcionPublica>,
    /**
     * Feedback genérico de la pregunta (D36), para mostrar el resultado sin conexión. Es un mensaje corto que no revela la
     * respuesta (así se pide al generarlo). null si la pregunta no tiene ninguno; las apps viejas lo ignoran.
     */
    val feedbackGenerico: RespuestaFeedbackGenericoPublico? = null
)

/** Los tres mensajes genéricos de una pregunta: cuando responde bien, a medias y mal. Un nivel puede faltar. */
@Serializable
data class RespuestaFeedbackGenericoPublico(
    val correcto: String? = null,
    val medio: String? = null,
    val malo: String? = null
)

// ---------- Generación con IA (snake_case: contrato existente del panel admin) ----------

@Serializable
data class SolicitudGenerarPreguntas(
    @SerialName("cargo_id") val cargoId: String? = null,
    @SerialName("skill_id") val skillId: String? = null,
    val nivel: String,
    val cantidad: Int = 5,
    val tipo: String = "abierta_texto",
    val categoria: String = "tecnica",
    val modelo: String = "gpt-4o-mini",
    /** Con cargo o skill, el prompt lleva lo que piden las ofertas de empleo reales (D26). false = como antes. */
    @SerialName("usar_mercado") val usarMercado: Boolean = true
)

@Serializable
data class RespuestaPreguntaGenerada(
    @SerialName("pregunta_id") val preguntaId: String,
    @SerialName("generacion_id") val generacionId: String,
    val enunciado: String,
    val estado: String,
    @SerialName("tokens_input") val tokensEntrada: Int?,
    @SerialName("tokens_output") val tokensSalida: Int?,
    @SerialName("costo_usd") val costoUsd: Double?
)

@Serializable
data class RespuestaSkillEnOfertas(
    val nombre: String,
    val ofertas: Int
)

@Serializable
data class RespuestaFragmentoOferta(
    val texto: String,
    @SerialName("titulo_oferta") val tituloOferta: String,
    val fuente: String
)

/**
 * Qué ofertas de empleo se le pasaron a la IA, o por qué no se usaron (motivo + mensaje para el admin). Sin valores
 * por defecto: con encodeDefaults = false un campo con su valor por defecto no viajaría, y el panel lee todos.
 */
@Serializable
data class RespuestaContextoMercado(
    val usado: Boolean,
    val motivo: String?,
    val mensaje: String?,
    val consulta: String?,
    @SerialName("ofertas_analizadas") val ofertasAnalizadas: Int,
    val fuentes: List<String>,
    @SerialName("es_respaldo") val esRespaldo: Boolean,
    @SerialName("skills_frecuentes") val skillsFrecuentes: List<RespuestaSkillEnOfertas>,
    val fragmentos: List<RespuestaFragmentoOferta>
)

@Serializable
data class RespuestaGenerarPreguntas(
    @SerialName("preguntas_generadas") val preguntasGeneradas: Int,
    @SerialName("preguntas_con_error") val preguntasConError: Int,
    /** Válidas pero no guardadas por parecerse a otra del banco o del mismo lote (D37); se cobraron igual. */
    @SerialName("preguntas_descartadas") val preguntasDescartadas: Int,
    val preguntas: List<RespuestaPreguntaGenerada>,
    val descartadas: List<RespuestaPreguntaDescartada>,
    @SerialName("contexto_mercado") val contextoMercado: RespuestaContextoMercado? = null
)

/** Filtros que llegan como query params; el servicio los valida. */
data class ConsultaPreguntas(
    val estado: String? = null,
    val tipo: String? = null,
    val categoria: String? = null,
    val nivel: String? = null,
    val skillId: String? = null,
    val cargoId: String? = null,
    /** De este cargo o sin cargo (D26). */
    val paraCargoId: String? = null,
    val generadaPorIa: Boolean? = null,
    val pagina: Int? = null,
    val tamano: Int? = null
)

// ---------- Feedback genérico de las preguntas del banco (D36) ----------

/**
 * Completar el feedback genérico (correcto, medio, malo) de preguntas que ya están en el banco. Sin [preguntaIds] toma
 * las [limite] más antiguas a las que les falta algún nivel. Con [sobrescribir] reemplaza los textos que ya tienen.
 */
@Serializable
data class SolicitudCompletarFeedbackGenerico(
    val modelo: String = "gpt-4o-mini",
    val limite: Int = 10,
    @SerialName("pregunta_ids") val preguntaIds: List<String> = emptyList(),
    val sobrescribir: Boolean = false
)

@Serializable
data class RespuestaCompletarFeedbackGenerico(
    /** Preguntas a las que se les guardó feedback en esta llamada. */
    val actualizadas: Int,
    /** Preguntas para las que la IA no devolvió los tres textos válidos: siguen pendientes. */
    val omitidas: Int,
    /** Preguntas del banco (no rechazadas) a las que todavía les falta algún nivel. */
    val pendientes: Int,
    @SerialName("llamadas_ia") val llamadasIa: Int,
    @SerialName("costo_usd") val costoUsd: Double,
    @SerialName("pregunta_ids") val preguntaIds: List<String>,
    /** Código del error que cortó el proceso a mitad de camino (lo anterior quedó guardado); null si terminó. */
    @SerialName("detenido_por") val detenidoPor: String? = null
)

@Serializable
data class RespuestaEstadoFeedbackGenerico(
    /** Preguntas del banco (no rechazadas) a las que les falta al menos uno de los tres textos. */
    val pendientes: Int
)
