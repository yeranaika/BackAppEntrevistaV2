package PRUEBAS

import MODELOS.DetalleCorporalDto
import MODELOS.DetalleSkillReporte
import MODELOS.CategoriaHabilidad
import MODELOS.MetricaVideo
import MODELOS.NivelExperiencia
import MODELOS.PasoPlanDto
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
}
