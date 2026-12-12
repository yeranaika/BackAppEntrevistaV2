package PRUEBAS

import CONFIGURACION.CANTIDAD_FEATURES_DIVLARA
import CONFIGURACION.CargadorModeloDivlara
import ESQUEMAS.SolicitudPrediccionVision
import INTEGRACIONES.PredictorVisionLocal
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Motor embebido (MOTOR_MODO=local): el modelo ONNX corre en la misma JVM que el backend, sin
 * proceso aparte ni HTTP interno. Usa el modelo real del repositorio (models/divlara-d37-mlp),
 * el mismo artefacto que carga el proceso externo.
 */
class PRUEBA_MOTOR_EMBEBIDO {

    @Test
    fun `motor embebido carga el modelo real y predice`() = runBlocking {
        PredictorVisionLocal(CargadorModeloDivlara()).use { motor ->
            val estado = motor.estado()
            assertTrue(estado.cargado, "el modelo ${estado.version} debe cargar: ${estado.error ?: "sin error"}")

            val solicitud = SolicitudPrediccionVision(features = List(CANTIDAD_FEATURES_DIVLARA) { 0.0 })
            val resultado = motor.predecir(solicitud)

            assertTrue(resultado.predicciones.isNotEmpty(), "el modelo debe devolver predicciones")
            assertTrue(
                resultado.versionModelo == estado.version,
                "la predicción debe declarar la versión cargada (${estado.version}), vino ${resultado.versionModelo}"
            )
        }
    }

    @Test
    fun `motor embebido cierra sin errores`() {
        val motor = PredictorVisionLocal(CargadorModeloDivlara())
        motor.close()
        assertTrue(!motor.estado().cargado || motor.estado().estado.name.isNotBlank(), "tras close() el estado sigue consultable")
    }
}
