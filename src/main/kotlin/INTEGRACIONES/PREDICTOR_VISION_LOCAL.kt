package INTEGRACIONES

import CONFIGURACION.CargadorModeloDivlara
import CONFIGURACION.ResultadoPrediccionDivlara
import ESQUEMAS.SolicitudPrediccionVision
import SERVICIOS.MotorVision
import SERVICIOS.ServicioVision

/**
 * Motor embebido (T3.11 variante local): el modelo ONNX corre en la MISMA JVM que el backend, sin
 * proceso aparte ni HTTP interno. Se activa con MOTOR_MODO=local; por defecto el backend sigue
 * consultando al motor externo por HTTP (MOTOR_ENDPOINT), así Railway y las demos previas no cambian.
 *
 * La inferencia es la misma que en el proceso externo: ServicioVision (nucleo-vision) sobre el
 * CargadorModeloDivlara (onnxruntime), con respaldo automático a CPU si no hay CUDA (MODELO_DEVICE=cpu
 * fuerza CPU).
 */
class PredictorVisionLocal(
    private val cargador: CargadorModeloDivlara,
) : MotorVision {

    private val servicio = ServicioVision(cargador)

    init {
        cargador.cargarSiDisponible()
    }

    override suspend fun predecir(solicitud: SolicitudPrediccionVision): ResultadoPrediccionDivlara =
        servicio.predecir(solicitud)

    override fun estado() = cargador.estado()

    override fun close() = cargador.close()
}
