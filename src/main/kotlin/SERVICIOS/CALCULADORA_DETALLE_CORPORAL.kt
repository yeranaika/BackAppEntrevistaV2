package SERVICIOS

import CONFIGURACION.UMBRAL_NIVEL_LOGRADO
import MODELOS.DetalleCorporalDto
import MODELOS.DetalleSkillReporte
import MODELOS.EpisodiosConductaDto
import MODELOS.GESTO_BRAZOS_CRUZADOS
import MODELOS.MetricaVideo
import MODELOS.NivelExperiencia
import MODELOS.PasoPlanDto
import MODELOS.TramoEpisodioDto
import java.math.BigDecimal
import java.math.RoundingMode
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

/** Cada ventana de la app dura 500 ms. */
internal const val SEGUNDOS_POR_VENTANA = 0.5

/** Una ventana cuenta como "activa" para una conducta con valor >= este umbral (0-1). */
internal const val UMBRAL_VENTANA_ACTIVA = 0.5

/**
 * Umbrales por gesto: mirada más sensible; toque y brazos exigen confianza alta.
 *
 * El umbral del toque es 0,3: `toca_cara` (divlara-d37-mlp) se mueve en pasos de 1/16 y el
 * ruido del modelo vive por debajo de 0,375 (21 % de las ventanas en 0,25 o menos, 3 % en
 * 0,375 o más). Con 0,1 el reporte marcaba toques donde no los había (sesión real: 11 toques
 * en 43 s con valores de 0,125) y con 0,4 la conducta nunca cruzaba.
 */
internal const val UMBRAL_MIRADA = 0.4
internal const val UMBRAL_TOQUE = 0.3
internal const val UMBRAL_BRAZOS_CRUZADOS = 0.7

/** Rachas mínimas (ventanas seguidas): mirada y toque 0,5 s; brazos cruzados 1,5 s (brazos juntos no cuentan). */
internal const val RACHA_MINIMA_MIRADA = 1
internal const val RACHA_MINIMA_TOQUE = 1
internal const val RACHA_MINIMA_BRAZOS = 3

/** Factor sobre la cadencia real observada para considerar que hubo un hueco entre muestras. */
private const val FACTOR_HUECO_CADENCIA = 1.5

private const val CADENCIA_BASE_MS = 500L

private const val PASOS_PLAN_MINIMOS = 6
private const val PASOS_PLAN_MAXIMOS = 8

private fun MetricaVideo.gesto(clave: String): Double? = (gestos?.get(clave) as? JsonPrimitive)?.doubleOrNull

private fun redondear(valor: Double): Double = BigDecimal.valueOf(valor).setScale(1, RoundingMode.HALF_UP).toDouble()

/** Estima la cadencia real (ms) entre muestras consecutivas usando la mediana de los deltas positivos. */
internal fun cadenciaObservadaMs(ordenadas: List<MetricaVideo>): Long {
    val deltas = ordenadas.zipWithNext { a, b -> b.timestampMs - a.timestampMs }.filter { it > 0L }.sorted()
    if (deltas.isEmpty()) return CADENCIA_BASE_MS
    return deltas[(deltas.size - 1) / 2]
}

/**
 * Episodios de [clave]: rachas de ventanas consecutivas activas de al menos [rachaMinima] ventanas.
 * null si ninguna ventana trae la clave (reportes viejos o app sin ese gesto): "sin medir", no cero episodios.
 */
internal fun episodios(
    ventanas: List<MetricaVideo>,
    clave: String,
    rachaMinima: Int,
    duracionSeg: Double,
    umbral: Double = UMBRAL_VENTANA_ACTIVA,
    cadenciaMs: Long = cadenciaObservadaMs(ventanas)
): EpisodiosConductaDto? {
    if (ventanas.none { it.gesto(clave) != null }) return null
    val huecoMaximoMs = (cadenciaMs * FACTOR_HUECO_CADENCIA).toLong().coerceAtLeast(1L)
    val segundosPorMuestra = cadenciaMs / 1000.0
    // Cada racha guarda sus ventanas y su tramo en ms: el tramo es lo que alimenta la línea de tiempo
    // del feedback (si no, solo quedaban los totales y no se veía cuándo pasó cada cosa).
    val rachas = mutableListOf<Triple<Int, Long, Long>>()
    var actual = 0
    var inicioActual = 0L
    var finActual = 0L
    var anterior: Long? = null
    for (v in ventanas) {
        val activa = (v.gesto(clave) ?: 0.0) >= umbral
        val hueco = anterior != null && v.timestampMs - anterior > huecoMaximoMs
        if ((!activa || hueco) && actual > 0) {
            rachas += Triple(actual, inicioActual, finActual)
            actual = 0
        }
        if (activa) {
            if (actual == 0) inicioActual = v.timestampMs
            actual++
            finActual = v.timestampMs
        }
        anterior = v.timestampMs
    }
    if (actual > 0) rachas += Triple(actual, inicioActual, finActual)
    val validas = rachas.filter { it.first >= rachaMinima }
    val total = redondear(validas.sumOf { it.first } * segundosPorMuestra)
    // Segundos desde el inicio de las ventanas analizadas (no desde el reloj del dispositivo).
    val baseMs = ventanas.first().timestampMs
    return EpisodiosConductaDto(
        cantidad = validas.size,
        tiempoTotalSeg = total,
        duracionMaximaSeg = redondear((validas.maxOfOrNull { it.first } ?: 0) * segundosPorMuestra),
        porcentajeTiempo = if (duracionSeg > 0) redondear((total / duracionSeg * 100).coerceAtMost(100.0)) else null,
        tramos = validas.map {
            TramoEpisodioDto(
                inicioSeg = redondear((it.second - baseMs) / 1000.0),
                finSeg = redondear((it.third - baseMs) / 1000.0)
            )
        }
    )
}

/** Informe corporal detallado de las ventanas de una sesión. null si no hay ventanas. */
fun calcularDetalleCorporal(ventanas: List<MetricaVideo>, duracionSesionSeg: Double? = null): DetalleCorporalDto? {
    if (ventanas.isEmpty()) return null
    val ordenadas = ventanas.sortedBy { it.timestampMs }
    val cadenciaMs = cadenciaObservadaMs(ordenadas)
    val duracionVentanasSeg = redondear(((ordenadas.last().timestampMs - ordenadas.first().timestampMs) + cadenciaMs) / 1000.0)
    val duracion = duracionSesionSeg?.takeIf { it > 0.0 }?.let(::redondear) ?: duracionVentanasSeg
    val rostro = ordenadas.mapNotNull { it.gesto("rostro_visible") }
    val gesticula = ordenadas.mapNotNull { it.gesto("gesticula_manos") }
    val mirada = episodios(ordenadas, "mirada_fuera", RACHA_MINIMA_MIRADA, duracion, UMBRAL_MIRADA, cadenciaMs)
    val toques = episodios(ordenadas, "toca_cara", RACHA_MINIMA_TOQUE, duracion, UMBRAL_TOQUE, cadenciaMs)
    val brazos = episodios(ordenadas, GESTO_BRAZOS_CRUZADOS, RACHA_MINIMA_BRAZOS, duracion, UMBRAL_BRAZOS_CRUZADOS, cadenciaMs)
    return DetalleCorporalDto(
        duracionAnalizadaSeg = duracion,
        rostroVisiblePct = rostro.takeIf { it.isNotEmpty() }?.let { r -> redondear(r.count { it >= UMBRAL_VENTANA_ACTIVA } * 100.0 / r.size) },
        contactoVisualPromedio = ordenadas.mapNotNull { it.contactoVisual?.toDouble() }.takeIf { it.isNotEmpty() }?.average()?.let(::redondear),
        posturaPromedio = ordenadas.mapNotNull { it.postura?.toDouble() }.takeIf { it.isNotEmpty() }?.average()?.let(::redondear),
        gesticulacionPromedio = gesticula.takeIf { it.isNotEmpty() }?.average()?.let { redondear(it * 100) },
        desviosMirada = mirada,
        toquesCara = toques,
        brazosCruzados = brazos,
        observaciones = observaciones(mirada, toques, brazos, duracion)
    )
}

private fun segundos(valor: Double): String = if (valor % 1.0 == 0.0) valor.toInt().toString() else valor.toString().replace('.', ',')

private fun observaciones(
    mirada: EpisodiosConductaDto?,
    toques: EpisodiosConductaDto?,
    brazos: EpisodiosConductaDto?,
    duracionSeg: Double
): List<String> = listOfNotNull(
    mirada?.takeIf { it.cantidad > 0 }?.let {
        "Miraste fuera de cámara ${veces(it.cantidad)} durante ${segundos(it.tiempoTotalSeg)} s en total (la más larga, ${segundos(it.duracionMaximaSeg)} s)"
    },
    toques?.takeIf { it.cantidad > 0 }?.let { "Te tocaste la cara ${veces(it.cantidad)} durante ${segundos(it.tiempoTotalSeg)} s en total" },
    brazos?.takeIf { it.cantidad > 0 }?.let {
        "Mantuviste los brazos cruzados ${veces(it.cantidad)} durante ${segundos(it.tiempoTotalSeg)} s (${segundos(it.porcentajeTiempo ?: 0.0)} % de los ${segundos(duracionSeg)} s analizados)"
    }
)

private fun veces(n: Int) = if (n == 1) "1 vez" else "$n veces"

/**
 * Plan de estudio de 6 a 8 pasos por tema (título, detalle y recursos de ejemplo) según el cargo, el nivel, los
 * puntajes bajos y las conductas corporales medidas. Sin datos personales: todo sale de los puntajes del reporte.
 */
fun planEstudioDetallado(
    cargo: String,
    nivel: NivelExperiencia,
    detalles: List<DetalleSkillReporte>,
    corporal: DetalleCorporalDto?
): List<PasoPlanDto> {
    val nombre = nombreNivel(nivel)
    val tecnicos = detalles.filter { it.puntaje.toDouble() < UMBRAL_NIVEL_LOGRADO }.sortedBy { it.puntaje }.take(3).map {
        PasoPlanDto(
            "Reforzar ${it.nombre}",
            "Tu puntaje fue ${it.puntaje.setScale(0, RoundingMode.HALF_UP)}/100: repasa los fundamentos de ${it.nombre} esperados para el nivel $nombre de $cargo y resuelve ejercicios cortos.",
            listOf("Documentación oficial de ${it.nombre}", "Ejercicios prácticos de ${it.nombre}")
        )
    }
    val cuerpo = listOfNotNull(
        corporal?.takeIf { (it.desviosMirada?.cantidad ?: 0) > 0 || (it.contactoVisualPromedio ?: 100.0) < UMBRAL_NIVEL_LOGRADO }?.let {
            PasoPlanDto(
                "Mantener el contacto visual",
                "Mira al lente mientras respondes y desvía la vista solo un instante para pensar. Graba una respuesta de 1 minuto y cuenta las veces que miras fuera.",
                listOf("Práctica frente a la cámara con un punto fijo", "Simulacro grabado de entrevista")
            )
        },
        corporal?.takeIf { (it.toquesCara?.cantidad ?: 0) > 0 || (it.brazosCruzados?.cantidad ?: 0) > 0 }?.let {
            PasoPlanDto(
                "Postura abierta y manos tranquilas",
                "Apoya las manos sobre la mesa, evita cruzar los brazos y tocarte la cara; usa gestos amplios y pausados al explicar.",
                listOf("Revisión de tu grabación en cámara lenta", "Guía de lenguaje corporal en entrevistas")
            )
        },
        corporal?.takeIf { (it.posturaPromedio ?: 100.0) < UMBRAL_NIVEL_LOGRADO }?.let {
            PasoPlanDto(
                "Cuidar la postura",
                "Siéntate con la espalda recta y el torso de frente a la cámara, con el encuadre a la altura de los hombros.",
                listOf("Checklist de encuadre y postura antes de grabar")
            )
        }
    )
    val generales = listOf(
        PasoPlanDto(
            "Estructurar respuestas con el método STAR",
            "Ordena cada ejemplo en Situación, Tarea, Acción y Resultado para que tus respuestas de $cargo sean claras y breves.",
            listOf("Plantilla STAR", "Banco de preguntas de comportamiento")
        ),
        PasoPlanDto(
            "Preparar ejemplos propios",
            "Escribe 3 casos reales de tus proyectos relevantes para $cargo (nivel $nombre) con su resultado medible.",
            listOf("Bitácora de logros", "Tu portafolio o repositorio")
        ),
        PasoPlanDto(
            "Simulacros cronometrados",
            "Haz entrevistas de práctica con tiempo límite por respuesta y revisa tu reporte después de cada una.",
            listOf("Entrevistas de práctica en la app")
        ),
        PasoPlanDto(
            "Revisar tus respuestas grabadas",
            "Escúchate y anota muletillas, silencios largos y conceptos que faltaron.",
            listOf("Transcripción de tus respuestas", "Conceptos señalados en tu reporte")
        ),
        PasoPlanDto(
            "Repasar fundamentos del cargo",
            "Revisa los temas centrales de $cargo para el nivel $nombre y resume cada uno en tus propias palabras.",
            listOf("Descripciones de cargo similares", "Roadmap del área")
        ),
        PasoPlanDto(
            "Medir tu avance",
            "Repite la entrevista en una semana y compara tus puntajes técnico, blando y corporal con este reporte.",
            listOf("Historial de reportes en la app")
        )
    )
    return (tecnicos + cuerpo + generales).take(PASOS_PLAN_MAXIMOS).also { check(it.size >= PASOS_PLAN_MINIMOS) }
}
