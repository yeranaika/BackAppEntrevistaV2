package SERVICIOS

import CONFIGURACION.ProveedorEstadoModeloDivlara
import CONFIGURACION.ResultadoPrediccionDivlara
import ESQUEMAS.SolicitudPrediccionVision

/**
 * Lo que el controlador de visión necesita: convertir una solicitud (features o ventana de landmarks) en las
 * predicciones del modelo. El backend lo implementa con un cliente HTTP al motor; el motor, con el modelo cargado.
 */
fun interface PredictorVision {
    suspend fun predecir(solicitud: SolicitudPrediccionVision): ResultadoPrediccionDivlara
}

/**
 * Qué necesita el backend del motor de visión, sea cual sea dónde corra: predecir, exponer el estado
 * del modelo (para /health) y poder cerrarse al apagar. El cliente HTTP y el predictor embebido en la
 * misma JVM (MOTOR_MODO=local) implementan este mismo contrato.
 */
interface MotorVision : PredictorVision, ProveedorEstadoModeloDivlara, AutoCloseable
