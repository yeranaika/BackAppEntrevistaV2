package MODELOS

import UTILIDADES.transaccion
import org.jetbrains.exposed.sql.insert
import org.jetbrains.exposed.sql.statements.UpdateBuilder
import org.jetbrains.exposed.sql.transactions.TransactionManager
import java.math.BigDecimal
import java.time.Instant
import java.time.OffsetDateTime
import java.util.UUID

private const val ESTADO_REVISION_ERROR = "error_parse"

/** Una pregunta válida del LLM con su parte del costo de la llamada. */
data class PreguntaGenerada(
    val contenido: ContenidoPregunta,
    val tokensEntrada: Int?,
    val tokensSalida: Int?,
    val costoUsd: Double?
)

/** Todo lo necesario para auditar una llamada al LLM. */
data class TrazaGeneracion(
    val cargoId: UUID?,
    val skillId: UUID?,
    val nivel: NivelExperiencia,
    val modelo: String,
    val prompt: String,
    val respuestaCruda: String?,
    val tokensEntrada: Int?,
    val tokensSalida: Int?
)

data class IdsGenerados(val preguntaId: UUID, val generacionId: UUID)

/** Lectura del gasto de la generación con IA: lo único que necesita el tope mensual (D23). */
fun interface LectorUsosGeneracionIa {
    /** Usos registrados (lotes y fallos) con fecha en [desde, hasta): base del tope mensual de gasto (D23). */
    suspend fun usosEntre(desde: Instant, hasta: Instant): List<UsoIaRegistrado>
}

interface RepositorioGeneracionPreguntaIa : LectorUsosGeneracionIa {
    /** Guarda las preguntas (estado pendiente) con su trazabilidad, todo o nada. */
    suspend fun guardarLote(traza: TrazaGeneracion, preguntas: List<PreguntaGenerada>): List<IdsGenerados>

    /** Preguntas del banco con las que se compara antes de generar (para pedirle a la IA que no las repita). */
    suspend fun existentesParaComparar(alcance: AlcanceComparacion): List<PreguntaExistente> = emptyList()

    /**
     * Igual que [guardarLote], pero no guarda las preguntas que se parecen a otras del [alcance]. [separar] recibe lo que hay
     * en el banco y devuelve, por pregunta del lote, con qué se parece (null = se guarda). Sin implementación propia no filtra.
     */
    suspend fun guardarLoteSinSimilares(
        traza: TrazaGeneracion,
        preguntas: List<PreguntaGenerada>,
        alcance: AlcanceComparacion,
        separar: (List<PreguntaExistente>) -> List<PreguntaSimilar?>
    ): LoteGuardado = LoteGuardado(guardarLote(traza, preguntas), emptyList())

    /** Registra una llamada cuyo resultado no se pudo usar (para auditar costo y fallas). */
    suspend fun registrarFallo(traza: TrazaGeneracion)
}

class RepositorioGeneracionPreguntaIaExposed : RepositorioGeneracionPreguntaIa {

    override suspend fun guardarLote(traza: TrazaGeneracion, preguntas: List<PreguntaGenerada>): List<IdsGenerados> =
        transaccion { insertarLote(traza, preguntas) }

    /** Debe llamarse dentro de una transacción. */
    private fun insertarLote(traza: TrazaGeneracion, preguntas: List<PreguntaGenerada>): List<IdsGenerados> {
            val ahora = OffsetDateTime.now()
            return preguntas.map { generada ->
                val ids = IdsGenerados(UUID.randomUUID(), UUID.randomUUID())
                insertarPreguntaConOpciones(ids.preguntaId, generada.contenido, EstadoPregunta.PENDIENTE, esGeneradaPorIa = true, ahora)
                TablaGeneracionPreguntaIa.insert {
                    it[generacionId] = ids.generacionId
                    it[preguntaId] = ids.preguntaId
                    escribirTraza(it, traza, ahora)
                    it[respuestaRaw] = traza.respuestaCruda
                    it[parseExitoso] = true
                    it[tokensInput] = generada.tokensEntrada
                    it[tokensOutput] = generada.tokensSalida
                    it[costoUsd] = generada.costoUsd?.let(BigDecimal::valueOf)
                    it[estadoRevision] = EstadoPregunta.PENDIENTE.valorTrazabilidad
                }
                ids
            }
        }

    override suspend fun existentesParaComparar(alcance: AlcanceComparacion): List<PreguntaExistente> =
        transaccion { leerExistentesParaComparar(alcance) }

    override suspend fun guardarLoteSinSimilares(
        traza: TrazaGeneracion,
        preguntas: List<PreguntaGenerada>,
        alcance: AlcanceComparacion,
        separar: (List<PreguntaExistente>) -> List<PreguntaSimilar?>
    ): LoteGuardado = transaccion {
        // Dos generaciones del mismo alcance a la vez no pueden leer el banco antes de que la otra guarde.
        val llave = "pregunta|${alcance.skillId}|${alcance.cargoId}|${alcance.nivel.valorBd}|${alcance.tipo.valorBd}|${alcance.categoria.valorBd}"
        // shortcut: el candado es de Postgres; H2 (pruebas) no lo tiene y ahí no hay concurrencia real.
        if (TransactionManager.current().db.vendor == "postgresql") {
            TransactionManager.current().exec("SELECT pg_advisory_xact_lock(hashtext('$llave'))")
        }
        val coincidencias = separar(leerExistentesParaComparar(alcance))
        val descartadas = coincidencias.mapIndexedNotNull { i, c -> c?.let { DescartadaPorSimilar(i, it) } }
        val nuevas = preguntas.filterIndexed { i, _ -> coincidencias[i] == null }
        LoteGuardado(insertarLote(traza, nuevas), descartadas)
    }

    override suspend fun registrarFallo(traza: TrazaGeneracion) {
        transaccion {
            TablaGeneracionPreguntaIa.insert {
                it[generacionId] = UUID.randomUUID()
                it[preguntaId] = null
                escribirTraza(it, traza, OffsetDateTime.now())
                it[respuestaRaw] = traza.respuestaCruda
                it[parseExitoso] = false
                it[tokensInput] = traza.tokensEntrada
                it[tokensOutput] = traza.tokensSalida
                it[costoUsd] = null
                it[estadoRevision] = ESTADO_REVISION_ERROR
            }
        }
    }

    override suspend fun usosEntre(desde: Instant, hasta: Instant): List<UsoIaRegistrado> =
        transaccion { leerUsosGeneracionPreguntas(desde, hasta) }

    private fun escribirTraza(fila: UpdateBuilder<*>, traza: TrazaGeneracion, ahora: OffsetDateTime) {
        fila[TablaGeneracionPreguntaIa.cargoId] = traza.cargoId
        fila[TablaGeneracionPreguntaIa.skillId] = traza.skillId
        fila[TablaGeneracionPreguntaIa.nivelSolicitado] = traza.nivel.valorBd
        fila[TablaGeneracionPreguntaIa.modeloLlm] = traza.modelo
        fila[TablaGeneracionPreguntaIa.promptEnviado] = traza.prompt
        fila[TablaGeneracionPreguntaIa.fechaGeneracion] = ahora
    }
}
