package CONTROLADORES

import ESQUEMAS.RespuestaCompraVerificada
import ESQUEMAS.SolicitudCanjearCodigo
import ESQUEMAS.SolicitudCrearCodigo
import ESQUEMAS.SolicitudVerificarCompra
import MIDDLEWARES.soloAdmin
import SERVICIOS.ServicioSuscripcion
import UTILIDADES.responderConMensaje
import UTILIDADES.usuarioIdDesdeJwt
import VISTAS.aRespuesta
import CONFIGURACION.LIMITE_CANJE
import io.ktor.http.*
import io.ktor.server.auth.*
import io.ktor.server.plugins.ratelimit.rateLimit
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*

/**
 * POST /billing/google/verify   activa premium con una compra de Google Play
 * GET  /billing/status          estado de la suscripción (Android); a un premium, los reportes con IA que le quedan (D29)
 * POST /billing/code/redeem     canjea un código promocional (Android); responde el mismo estado
 * POST /billing/admin/codes     crea códigos (admin)
 * GET  /billing/admin/codes     lista todos los códigos emitidos (admin; panel)
 */
fun Route.controladorSuscripcion(servicio: ServicioSuscripcion) {
    route("/billing") {
        authenticate("auth-jwt") {
            post("/google/verify") {
                val solicitud = call.receive<SolicitudVerificarCompra>()
                servicio.verificarCompraGoogle(call.usuarioIdDesdeJwt(), solicitud.productoId, solicitud.tokenCompra)
                call.responderConMensaje(RespuestaCompraVerificada(status = "premium_active"), "Compra verificada; tu cuenta ya es premium")
            }

            get("/status") {
                call.respond(servicio.estadoConCupoIa(call.usuarioIdDesdeJwt()).aRespuesta())
            }

            // Límite por IP (E3): sin él, un atacante prueba códigos a la velocidad que quiera.
            rateLimit(LIMITE_CANJE) {
                post("/code/redeem") {
                    val solicitud = call.receive<SolicitudCanjearCodigo>()
                    call.responderConMensaje(servicio.canjearCodigo(call.usuarioIdDesdeJwt(), solicitud.codigo).aRespuesta(), "Código canjeado; tu cuenta ya es premium")
                }
            }
        }

        route("/admin") {
            soloAdmin {
                // Listado del panel (E2): todos los códigos, del más reciente al más antiguo.
                get("/codes") {
                    call.respond(servicio.listarCodigos().map { it.aRespuesta() })
                }
                post("/codes") {
                    call.responderConMensaje(
                        servicio.crearCodigo(call.receive<SolicitudCrearCodigo>()).aRespuesta(),
                        "Código promocional creado",
                        HttpStatusCode.Created
                    )
                }
            }
        }
    }
}
