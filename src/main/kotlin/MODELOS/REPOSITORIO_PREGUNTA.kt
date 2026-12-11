package MODELOS

import UTILIDADES.transaccion
import org.jetbrains.exposed.sql.Op
import org.jetbrains.exposed.sql.Query
import org.jetbrains.exposed.sql.Random
import org.jetbrains.exposed.sql.ResultRow
import org.jetbrains.exposed.sql.SortOrder
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.SqlExpressionBuilder.inList
import org.jetbrains.exposed.sql.SqlExpressionBuilder.isNull
import org.jetbrains.exposed.sql.SqlExpressionBuilder.neq
import org.jetbrains.exposed.sql.SqlExpressionBuilder.notInList
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.or
import org.jetbrains.exposed.sql.deleteWhere
import org.jetbrains.exposed.sql.insert
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.statements.UpdateBuilder
import org.jetbrains.exposed.sql.update
import java.time.OffsetDateTime
import java.util.UUID

interface RepositorioPregunta {
    suspend fun crear(contenido: ContenidoPregunta, estado: EstadoPregunta): Pregunta
    suspend fun buscarPorId(id: UUID): Pregunta?
    suspend fun listar(filtro: FiltroPreguntas, pagina: Int, tamano: Int): PaginaPreguntas

    /** Preguntas al azar que cumplen el filtro (para servirlas a usuarios). */
    suspend fun listarAlAzar(filtro: FiltroPreguntas, cantidad: Int): List<Pregunta>

    /** Preguntas APROBADAS al azar según el criterio (para armar una sesión de entrevista). */
    suspend fun seleccionarAprobadas(criterio: CriterioSeleccionPreguntas, cantidad: Int): List<Pregunta>

    /** Reemplaza enunciado, rúbrica y opciones; la pregunta vuelve a revisión. false si no existe. */
    suspend fun reemplazarContenido(id: UUID, contenido: ContenidoPregunta): Boolean

    /** También deja constancia en la trazabilidad de IA (estado_revision y quién revisó). */
    suspend fun cambiarEstado(id: UUID, estado: EstadoPregunta, motivoRechazo: String?, revisadoPor: UUID?): Boolean

    suspend fun eliminar(id: UUID): Boolean

    /** Aprobadas y pendientes del [alcance] (las más recientes, hasta [LIMITE_PREGUNTAS_A_COMPARAR]), sin la pregunta [excluirId]. */
    suspend fun existentesParaComparar(alcance: AlcanceComparacion, excluirId: UUID? = null): List<PreguntaExistente>
}

const val LIMITE_PREGUNTAS_A_COMPARAR = 200

/** Debe llamarse dentro de una transacción. */
internal fun leerExistentesParaComparar(alcance: AlcanceComparacion, excluirId: UUID? = null): List<PreguntaExistente> {
    val condiciones = listOfNotNull(
        TablaPregunta.estado inList listOf(EstadoPregunta.APROBADA.valorBd, EstadoPregunta.PENDIENTE.valorBd),
        TablaPregunta.tipoPregunta eq alcance.tipo.valorBd,
        TablaPregunta.categoriaHabilidad eq alcance.categoria.valorBd,
        TablaPregunta.nivelDificultad eq alcance.nivel.valorBd,
        // Con skill se compara dentro del skill; sin skill, dentro del cargo; sin ninguno, solo con las generales.
        when {
            alcance.skillId != null -> TablaPregunta.skillId eq alcance.skillId
            alcance.cargoId != null -> TablaPregunta.cargoId eq alcance.cargoId
            else -> TablaPregunta.skillId.isNull() and TablaPregunta.cargoId.isNull()
        },
        excluirId?.let { TablaPregunta.preguntaId neq it }
    )
    return TablaPregunta.selectAll()
        .where { condiciones.reduce<Op<Boolean>, Op<Boolean>> { a, b -> a and b } }
        .orderBy(TablaPregunta.fechaCreacion to SortOrder.DESC)
        .limit(LIMITE_PREGUNTAS_A_COMPARAR)
        .map {
            PreguntaExistente(
                it[TablaPregunta.preguntaId], it[TablaPregunta.enunciado],
                EstadoPregunta.desdeBd(it[TablaPregunta.estado]) ?: EstadoPregunta.PENDIENTE, it[TablaPregunta.vecesUsada]
            )
        }
}

class RepositorioPreguntaExposed : RepositorioPregunta {

    override suspend fun crear(contenido: ContenidoPregunta, estado: EstadoPregunta): Pregunta = transaccion {
        val id = UUID.randomUUID()
        insertarPreguntaConOpciones(id, contenido, estado, esGeneradaPorIa = false, OffsetDateTime.now())
        buscar(id)!!
    }

    override suspend fun buscarPorId(id: UUID): Pregunta? = transaccion { buscar(id) }

    override suspend fun existentesParaComparar(alcance: AlcanceComparacion, excluirId: UUID?): List<PreguntaExistente> =
        transaccion { leerExistentesParaComparar(alcance, excluirId) }

    override suspend fun listar(filtro: FiltroPreguntas, pagina: Int, tamano: Int): PaginaPreguntas = transaccion {
        val total = consulta(filtro).count()
        val filas = consulta(filtro)
            .orderBy(TablaPregunta.fechaCreacion to SortOrder.DESC)
            .limit(tamano, offset = ((pagina - 1).toLong() * tamano))
            .toList()
        PaginaPreguntas(conOpciones(filas), total, pagina, tamano)
    }

    override suspend fun listarAlAzar(filtro: FiltroPreguntas, cantidad: Int): List<Pregunta> = transaccion {
        conOpciones(consulta(filtro).orderBy(Random()).limit(cantidad).toList())
    }

    override suspend fun seleccionarAprobadas(criterio: CriterioSeleccionPreguntas, cantidad: Int): List<Pregunta> = transaccion {
        if (cantidad <= 0) return@transaccion emptyList()
        val condiciones = listOfNotNull(
            TablaPregunta.estado eq EstadoPregunta.APROBADA.valorBd,
            TablaPregunta.nivelDificultad eq criterio.nivel.valorBd,
            TablaPregunta.categoriaHabilidad eq criterio.categoria.valorBd,
            criterio.cargoId?.let { TablaPregunta.cargoId eq it },
            criterio.skillIds.takeIf { it.isNotEmpty() }?.let { TablaPregunta.skillId inList it },
            if (criterio.soloSinCargo) TablaPregunta.cargoId.isNull() else null,
            if (criterio.soloSinSkill) TablaPregunta.skillId.isNull() else null,
            criterio.tipos.takeIf { it.isNotEmpty() }?.let { tipos -> TablaPregunta.tipoPregunta inList tipos.map { it.valorBd } },
            criterio.excluir.takeIf { it.isNotEmpty() }?.let { TablaPregunta.preguntaId notInList it }
        )
        val filas = TablaPregunta.selectAll()
            .where { condiciones.reduce<Op<Boolean>, Op<Boolean>> { a, b -> a and b } }
            .orderBy(Random())
            .limit(cantidad)
            .toList()
        conOpciones(filas)
    }

    override suspend fun reemplazarContenido(id: UUID, contenido: ContenidoPregunta): Boolean = transaccion {
        val actualizadas = TablaPregunta.update({ TablaPregunta.preguntaId eq id }) {
            escribirContenido(it, contenido)
            it[estado] = EstadoPregunta.PENDIENTE.valorBd
            it[motivoRechazo] = null
        }
        if (actualizadas == 0) return@transaccion false
        TablaOpcionPregunta.deleteWhere { preguntaId eq id }
        insertarOpciones(id, contenido.opciones)
        // Nadie revisó el contenido nuevo: la traza de IA vuelve a pendiente y sin revisor, igual que la pregunta (D24).
        marcarTraza(id, EstadoPregunta.PENDIENTE, revisadoPor = null)
        true
    }

    override suspend fun cambiarEstado(id: UUID, estado: EstadoPregunta, motivoRechazo: String?, revisadoPor: UUID?): Boolean =
        transaccion {
            val actualizadas = TablaPregunta.update({ TablaPregunta.preguntaId eq id }) {
                it[TablaPregunta.estado] = estado.valorBd
                it[TablaPregunta.motivoRechazo] = motivoRechazo
            }
            marcarTraza(id, estado, revisadoPor)
            actualizadas > 0
        }

    override suspend fun eliminar(id: UUID): Boolean = transaccion {
        // En Postgres el FK ya borra en cascada; se hace explícito para no depender del esquema.
        TablaOpcionPregunta.deleteWhere { preguntaId eq id }
        TablaPregunta.deleteWhere { preguntaId eq id } > 0
    }

    // ---------- Apoyo ----------

    /** Refleja el estado de revisión en la trazabilidad de IA (no hace nada si la pregunta la escribió un admin). */
    private fun marcarTraza(id: UUID, estado: EstadoPregunta, revisadoPor: UUID?) {
        TablaGeneracionPreguntaIa.update({ TablaGeneracionPreguntaIa.preguntaId eq id }) {
            it[TablaGeneracionPreguntaIa.estadoRevision] = estado.valorTrazabilidad
            it[TablaGeneracionPreguntaIa.revisadoPor] = revisadoPor
        }
    }

    private fun consulta(filtro: FiltroPreguntas): Query {
        val condiciones = listOfNotNull(
            filtro.estado?.let { TablaPregunta.estado eq it.valorBd },
            filtro.tipo?.let { TablaPregunta.tipoPregunta eq it.valorBd },
            filtro.categoria?.let { TablaPregunta.categoriaHabilidad eq it.valorBd },
            filtro.nivel?.let { TablaPregunta.nivelDificultad eq it.valorBd },
            filtro.skillId?.let { TablaPregunta.skillId eq it },
            filtro.cargoId?.let { TablaPregunta.cargoId eq it },
            filtro.paraCargoId?.let { (TablaPregunta.cargoId eq it) or TablaPregunta.cargoId.isNull() },
            filtro.generadaPorIa?.let { TablaPregunta.generadaPorIa eq it }
        )
        val consulta = TablaPregunta.selectAll()
        return if (condiciones.isEmpty()) consulta else consulta.where { condiciones.reduce<Op<Boolean>, Op<Boolean>> { a, b -> a and b } }
    }

    private fun buscar(id: UUID): Pregunta? =
        TablaPregunta.selectAll().where { TablaPregunta.preguntaId eq id }.limit(1).toList().let(::conOpciones).firstOrNull()

    /** Carga las opciones de todas las preguntas en una sola consulta. */
    private fun conOpciones(filas: List<ResultRow>): List<Pregunta> {
        if (filas.isEmpty()) return emptyList()
        val ids = filas.map { it[TablaPregunta.preguntaId] }
        val opcionesPorPregunta = TablaOpcionPregunta
            .selectAll()
            .where { TablaOpcionPregunta.preguntaId inList ids }
            .orderBy(TablaOpcionPregunta.orden to SortOrder.ASC)
            .groupBy({ it[TablaOpcionPregunta.preguntaId] }) {
                OpcionPregunta(
                    id = it[TablaOpcionPregunta.opcionId],
                    texto = it[TablaOpcionPregunta.textoOpcion],
                    esCorrecta = it[TablaOpcionPregunta.esCorrecta],
                    explicacion = it[TablaOpcionPregunta.explicacion],
                    orden = it[TablaOpcionPregunta.orden].toInt()
                )
            }
        return filas.map { it.aPregunta(opcionesPorPregunta[it[TablaPregunta.preguntaId]].orEmpty()) }
    }

    private fun ResultRow.aPregunta(opciones: List<OpcionPregunta>) = Pregunta(
        id = this[TablaPregunta.preguntaId],
        skillId = this[TablaPregunta.skillId],
        cargoId = this[TablaPregunta.cargoId],
        tipo = TipoPregunta.desdeBd(this[TablaPregunta.tipoPregunta]) ?: error("tipo_pregunta desconocido"),
        categoria = CategoriaHabilidad.desdeBd(this[TablaPregunta.categoriaHabilidad]) ?: error("categoria desconocida"),
        nivel = NivelExperiencia.desdeBd(this[TablaPregunta.nivelDificultad]) ?: error("nivel_dificultad desconocido"),
        enunciado = this[TablaPregunta.enunciado],
        respuestaIdeal = this[TablaPregunta.respuestaIdeal],
        rubrica = this[TablaPregunta.rubricaEvaluacion],
        generadaPorIa = this[TablaPregunta.generadaPorIa],
        estado = EstadoPregunta.desdeBd(this[TablaPregunta.estado]) ?: error("estado de pregunta desconocido"),
        motivoRechazo = this[TablaPregunta.motivoRechazo],
        vecesUsada = this[TablaPregunta.vecesUsada],
        fechaCreacion = this[TablaPregunta.fechaCreacion],
        opciones = opciones
    )
}

/** Inserta la pregunta y sus opciones. Debe llamarse dentro de una transacción. */
internal fun insertarPreguntaConOpciones(
    id: UUID,
    contenido: ContenidoPregunta,
    estado: EstadoPregunta,
    esGeneradaPorIa: Boolean,
    ahora: OffsetDateTime
) {
    TablaPregunta.insert {
        it[preguntaId] = id
        escribirContenido(it, contenido)
        it[generadaPorIa] = esGeneradaPorIa
        it[TablaPregunta.estado] = estado.valorBd
        it[fechaCreacion] = ahora
    }
    insertarOpciones(id, contenido.opciones)
}

private fun escribirContenido(fila: UpdateBuilder<*>, contenido: ContenidoPregunta) {
    fila[TablaPregunta.skillId] = contenido.skillId
    fila[TablaPregunta.cargoId] = contenido.cargoId
    fila[TablaPregunta.tipoPregunta] = contenido.tipo.valorBd
    fila[TablaPregunta.categoriaHabilidad] = contenido.categoria.valorBd
    fila[TablaPregunta.nivelDificultad] = contenido.nivel.valorBd
    fila[TablaPregunta.enunciado] = contenido.enunciado
    fila[TablaPregunta.respuestaIdeal] = contenido.respuestaIdeal
    fila[TablaPregunta.rubricaEvaluacion] = contenido.rubrica
}

private fun insertarOpciones(preguntaId: UUID, opciones: List<NuevaOpcion>) {
    opciones.forEachIndexed { indice, opcion ->
        TablaOpcionPregunta.insert {
            it[opcionId] = UUID.randomUUID()
            it[TablaOpcionPregunta.preguntaId] = preguntaId
            it[textoOpcion] = opcion.texto
            it[esCorrecta] = opcion.esCorrecta
            it[explicacion] = opcion.explicacion
            it[orden] = (indice + 1).toShort()
        }
    }
}
