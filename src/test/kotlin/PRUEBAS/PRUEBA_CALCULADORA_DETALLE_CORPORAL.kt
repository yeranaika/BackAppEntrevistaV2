package PRUEBAS

import MODELOS.DetalleCorporalDto
import MODELOS.DetalleSkillReporte
import MODELOS.CategoriaHabilidad
import MODELOS.GESTO_BRAZOS_CRUZADOS
import MODELOS.MetricaVideo
import MODELOS.NivelExperiencia
import MODELOS.PasoPlanDto
import SERVICIOS.RACHA_MINIMA_BRAZOS
import SERVICIOS.RACHA_MINIMA_MIRADA
import SERVICIOS.RACHA_MINIMA_TOQUE
import SERVICIOS.UMBRAL_BRAZOS_CRUZADOS
import SERVICIOS.UMBRAL_MIRADA
import SERVICIOS.UMBRAL_TOQUE
import SERVICIOS.cadenciaObservadaMs
import SERVICIOS.calcularDetalleCorporal
import SERVICIOS.planEstudioDetallado
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.math.BigDecimal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PruebaCalculadoraDetalleCorporal {
    private fun ventana(i: Int, vararg gestos: Pair<String, Double>, contacto: Int? = null, postura: Int? = null) = MetricaVideo(
        timestampMs = i * 500L,
        contactoVisual = contacto?.let { BigDecimal(it) },
        postura = postura?.let { BigDecimal(it) },
        confianza = null,
        gestos = gestos.takeIf { it.isNotEmpty() }?.let { g -> JsonObject(g.associate { it.first to JsonPrimitive(it.second) }) }
    )

    @Test
    fun `sin ventanas no hay detalle corporal`() {
        assertNull(calcularDetalleCorporal(emptyList()))
    }

    @Test
    fun `la mirada fuera y el toque en la cara cuentan desde 1 ventana`() {
        // mirada: 1 ventana suelta + racha de 3 (2 episodios); toca_cara: 1 ventana suelta + racha de 2.
        val vs = listOf(
            ventana(0, "mirada_fuera" to 0.9, "toca_cara" to 0.0),
            ventana(1, "mirada_fuera" to 0.1, "toca_cara" to 0.8),
            ventana(2, "mirada_fuera" to 0.5, "toca_cara" to 0.0),
            ventana(3, "mirada_fuera" to 0.7, "toca_cara" to 0.6),
            ventana(4, "mirada_fuera" to 1.0, "toca_cara" to 0.9),
            ventana(5, "mirada_fuera" to 0.0, "toca_cara" to 0.0)
        )
        val d = calcularDetalleCorporal(vs)!!
        assertEquals(3.0, d.duracionAnalizadaSeg)
        assertEquals(2, d.desviosMirada!!.cantidad)
        assertEquals(2.0, d.desviosMirada!!.tiempoTotalSeg)
        assertEquals(1.5, d.desviosMirada!!.duracionMaximaSeg)
        assertEquals(66.7, d.desviosMirada!!.porcentajeTiempo)
        assertEquals(2, d.toquesCara!!.cantidad)
        assertEquals(1.5, d.toquesCara!!.tiempoTotalSeg)
        assertEquals(1.0, d.toquesCara!!.duracionMaximaSeg)
        assertTrue(d.observaciones.any { it.startsWith("Miraste fuera de cámara 2 veces") })
    }

    @Test
    fun `un hueco de tiempo corta la racha`() {
        // 2 ventanas + hueco de 4 s + 1 ventana: sin el corte serían 3 seguidas y contarían como brazos cruzados.
        fun v(ms: Long) = MetricaVideo(ms, null, null, null, JsonObject(mapOf("brazos_cruzados" to JsonPrimitive(1.0))))
        assertEquals(0, calcularDetalleCorporal(listOf(v(0), v(500), v(5000)))!!.brazosCruzados!!.cantidad)
        assertEquals(1, calcularDetalleCorporal(listOf(v(0), v(500), v(1000)))!!.brazosCruzados!!.cantidad)
    }

    @Test
    fun `los episodios traen su tramo en el tiempo para la línea de tiempo del feedback`() {
        val activo = setOf(2, 3, 4, 5, 8, 9, 10)
        val vs = (0..10).map { ventana(it, "brazos_cruzados" to if (it in activo) 1.0 else 0.0) }
        val brazos = calcularDetalleCorporal(vs)!!.brazosCruzados!!
        assertEquals(2, brazos.cantidad)
        // Racha 1: ventanas 2-5 -> 1,0 s a 2,5 s. Racha 2: ventanas 8-10 -> 4,0 s a 5,0 s.
        assertEquals(listOf(1.0 to 2.5, 4.0 to 5.0), brazos.tramos.map { it.inicioSeg to it.finSeg })
        // Los totales no cambian: 7 ventanas activas de 0,5 s = 3,5 s; la más larga, 4 ventanas = 2,0 s.
        assertEquals(3.5, brazos.tiempoTotalSeg)
        assertEquals(2.0, brazos.duracionMaximaSeg)
    }

    @Test
    fun `sin la clave brazos_cruzados queda null y sin gestos todo queda null`() {
        val d = calcularDetalleCorporal(listOf(ventana(0, "toca_cara" to 0.0, contacto = 80, postura = 60), ventana(1, contacto = 60)))!!
        assertNull(d.brazosCruzados)
        assertNull(d.desviosMirada)
        assertNull(d.rostroVisiblePct)
        assertNull(d.gesticulacionPromedio)
        assertEquals(70.0, d.contactoVisualPromedio)
        assertEquals(60.0, d.posturaPromedio)
        assertTrue(d.observaciones.isEmpty())
    }

    @Test
    fun `brazos cruzados, rostro visible y gesticulacion`() {
        val vs = (0..5).map { ventana(it, "brazos_cruzados" to if (it < 3) 1.0 else 0.0, "rostro_visible" to if (it == 3) 0.0 else 1.0, "gesticula_manos" to 0.5) }
        val d = calcularDetalleCorporal(vs)!!
        assertEquals(1, d.brazosCruzados!!.cantidad)
        assertEquals(50.0, d.brazosCruzados!!.porcentajeTiempo)
        assertEquals(83.3, d.rostroVisiblePct)
        assertEquals(50.0, d.gesticulacionPromedio)
    }

    @Test
    fun `brazos juntos alternando 0,4-0,55 no producen episodios`() {
        val vs = (0..49).map { ventana(it, "brazos_cruzados" to if (it % 2 == 0) 0.55 else 0.4) }
        val d = calcularDetalleCorporal(vs)!!
        assertEquals(0, d.brazosCruzados!!.cantidad)
        assertTrue(d.observaciones.isEmpty())
    }

    @Test
    fun `una mirada fuera de 1 ventana cuenta`() {
        val d = calcularDetalleCorporal(listOf(ventana(0, "mirada_fuera" to 0.0), ventana(1, "mirada_fuera" to 0.8), ventana(2, "mirada_fuera" to 0.0)))!!
        assertEquals(1, d.desviosMirada!!.cantidad)
        assertEquals(0.5, d.desviosMirada!!.duracionMaximaSeg)
    }

    @Test
    fun `un toque en la cara de 1 ventana cuenta`() {
        val d = calcularDetalleCorporal(listOf(ventana(0, "toca_cara" to 0.0), ventana(1, "toca_cara" to 0.6), ventana(2, "toca_cara" to 0.0)))!!
        assertEquals(1, d.toquesCara!!.cantidad)
        assertTrue(d.observaciones.any { it.startsWith("Te tocaste la cara 1 vez") })
    }

    @Test
    fun `el plan detallado tiene entre 6 y 8 pasos`() {
        fun detalle(p: Int) = DetalleSkillReporte(null, "SQL", CategoriaHabilidad.TECNICA, BigDecimal(p), null, null, 1)
        val sinNada = planEstudioDetallado("Backend", NivelExperiencia.JUNIOR, emptyList(), null)
        assertEquals(6, sinNada.size)
        val lleno = planEstudioDetallado(
            "Backend", NivelExperiencia.JUNIOR, listOf(detalle(10), detalle(20), detalle(30), detalle(40)),
            DetalleCorporalDto(contactoVisualPromedio = 30.0, posturaPromedio = 30.0)
        )
        assertEquals(8, lleno.size)
        assertTrue(lleno.all { it.detalle != null && it.recursos.isNotEmpty() })
    }

    @Test
    fun `los DTOs nuevos se serializan con los nombres acordados y toleran campos ausentes`() {
        val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }
        val texto = json.encodeToString(DetalleCorporalDto(duracionAnalizadaSeg = 10.0, brazosCruzados = null))
        assertTrue(texto.contains("\"duracionAnalizadaSeg\":10.0") && texto.contains("\"desviosMirada\":null"))
        val leido = json.decodeFromString<DetalleCorporalDto>("""{"duracionAnalizadaSeg":4.5,"toquesCara":{"cantidad":2}}""")
        assertEquals(2, leido.toquesCara!!.cantidad)
        assertNull(leido.toquesCara!!.porcentajeTiempo)
        assertTrue(leido.observaciones.isEmpty())
        val paso = json.decodeFromString<PasoPlanDto>("""{"titulo":"X"}""")
        assertNotNull(paso)
        assertTrue(paso.recursos.isEmpty())
    }

    private fun ventanaEn(ms: Long, vararg gestos: Pair<String, Double>) = MetricaVideo(
        timestampMs = ms,
        contactoVisual = null,
        postura = null,
        confianza = null,
        gestos = gestos.takeIf { it.isNotEmpty() }?.let { g -> JsonObject(g.associate { it.first to JsonPrimitive(it.second) }) }
    )

    @Test
    fun `cadencia de 6,75 s detecta episodios de brazos cruzados`() {
        val cadenciaMs = 6750L
        val vs = listOf(
            ventanaEn(0L * cadenciaMs, GESTO_BRAZOS_CRUZADOS to UMBRAL_BRAZOS_CRUZADOS + 0.2),
            ventanaEn(1L * cadenciaMs, GESTO_BRAZOS_CRUZADOS to UMBRAL_BRAZOS_CRUZADOS + 0.2),
            ventanaEn(2L * cadenciaMs, GESTO_BRAZOS_CRUZADOS to UMBRAL_BRAZOS_CRUZADOS + 0.2),
            ventanaEn(3L * cadenciaMs, GESTO_BRAZOS_CRUZADOS to 0.0),
            ventanaEn(4L * cadenciaMs, GESTO_BRAZOS_CRUZADOS to 0.0)
        )
        assertEquals(cadenciaMs, cadenciaObservadaMs(vs))
        val d = calcularDetalleCorporal(vs)!!
        assertEquals(1, d.brazosCruzados!!.cantidad)
        assertEquals(20.3, d.brazosCruzados!!.tiempoTotalSeg)
    }

    @Test
    fun `sesion de 108 s con pocas ventanas no infla duracion ni porcentaje`() {
        // 16 ventanas de 500 ms (8 s de muestras) dentro de una sesión real de 108 s.
        val vs = (0 until 16).map { ventana(it, GESTO_BRAZOS_CRUZADOS to 1.0) }
        val d = calcularDetalleCorporal(vs, duracionSesionSeg = 108.0)!!
        assertEquals(108.0, d.duracionAnalizadaSeg)
        assertTrue(d.duracionAnalizadaSeg!! != 8.0)
        assertTrue(d.brazosCruzados!!.porcentajeTiempo!! < 100.0)
        assertEquals(7.4, d.brazosCruzados!!.porcentajeTiempo)
        assertTrue(d.observaciones.none { it.contains("100 %") })
    }

    @Test
    fun `invariante episodios menor o igual a duracionTotalSeg dividido por rachaMinimaSeg`() {
        val cadenciaMs = 6750L
        val vs = (0 until 12).map { i ->
            ventanaEn(
                i * cadenciaMs,
                "mirada_fuera" to if (i % 2 == 0) UMBRAL_MIRADA + 0.2 else 0.0,
                "toca_cara" to if (i % 3 == 0) UMBRAL_TOQUE + 0.2 else 0.0,
                GESTO_BRAZOS_CRUZADOS to if (i in 0..2 || i in 5..7) UMBRAL_BRAZOS_CRUZADOS + 0.2 else 0.0
            )
        }
        val d = calcularDetalleCorporal(vs)!!
        val cadenciaSeg = cadenciaObservadaMs(vs) / 1000.0
        val duracionTotalSeg = d.duracionAnalizadaSeg!!
        assertTrue(d.desviosMirada!!.cantidad <= duracionTotalSeg / (RACHA_MINIMA_MIRADA * cadenciaSeg))
        assertTrue(d.toquesCara!!.cantidad <= duracionTotalSeg / (RACHA_MINIMA_TOQUE * cadenciaSeg))
        assertTrue(d.brazosCruzados!!.cantidad <= duracionTotalSeg / (RACHA_MINIMA_BRAZOS * cadenciaSeg))
    }

    @Test
    fun `hueco mayor a cadencia observada por 1,5 corta la racha`() {
        // Cadencia observada = 6750 ms -> hueco máximo = 10125 ms.
        // Salto de 15000 ms entre la segunda y tercera ventana divide 4 muestras activas en 2 + 2 (< RACHA_MINIMA_BRAZOS = 3).
        val conHueco = listOf(
            ventanaEn(0L, GESTO_BRAZOS_CRUZADOS to 1.0),
            ventanaEn(6750L, GESTO_BRAZOS_CRUZADOS to 1.0),
            ventanaEn(21750L, GESTO_BRAZOS_CRUZADOS to 1.0),
            ventanaEn(28500L, GESTO_BRAZOS_CRUZADOS to 1.0)
        )
        assertEquals(6750L, cadenciaObservadaMs(conHueco))
        assertEquals(0, calcularDetalleCorporal(conHueco)!!.brazosCruzados!!.cantidad)

        val sinHueco = listOf(
            ventanaEn(0L, GESTO_BRAZOS_CRUZADOS to 1.0),
            ventanaEn(6750L, GESTO_BRAZOS_CRUZADOS to 1.0),
            ventanaEn(13500L, GESTO_BRAZOS_CRUZADOS to 1.0),
            ventanaEn(20250L, GESTO_BRAZOS_CRUZADOS to 1.0)
        )
        assertEquals(1, calcularDetalleCorporal(sinHueco)!!.brazosCruzados!!.cantidad)
    }

    @Test
    fun `el ruido del modelo no cuenta como toque en la cara`() {
        // Sesión real de 43 s: ruido en 0,125 y 0,25 sin ningún toque → con el umbral en 0,1
        // el reporte decía «11 toques». Con 0,3 solo entra la señal fuerte (0,375 en adelante).
        val sinToque = (0 until 40).map { ventana(it, "toca_cara" to 0.0) } +
            listOf(ventana(40, "toca_cara" to 0.125), ventana(41, "toca_cara" to 0.25))
        assertEquals(0, calcularDetalleCorporal(sinToque)!!.toquesCara!!.cantidad)

        val conToque = sinToque + listOf(ventana(42, "toca_cara" to 0.5))
        val d = calcularDetalleCorporal(conToque)!!
        assertEquals(1, d.toquesCara!!.cantidad)
        assertEquals(0.5, d.toquesCara!!.duracionMaximaSeg)
    }
}
