package PRUEBAS

import ERRORES.ErrorServicioExterno
import ESQUEMAS.SolicitudRegistro
import MODELOS.ROL_ADMIN
import PRUEBAS.DOBLES.LoteLlmDePrueba
import PRUEBAS.DOBLES.ProveedorIaGrabador
import PRUEBAS.DOBLES.SistemaPrueba
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.patch
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Contrato HTTP del banco de preguntas y de la generación con IA (LLM falso). */
class PruebaControladorPregunta {
    private val json = Json { ignoreUnknownKeys = true }
    private val base = "/api/v1/admin/preguntas"

    private fun sistemaCon(proveedor: ProveedorIaGrabador = ProveedorIaGrabador(LoteLlmDePrueba.json(2, "abierta_texto"))) =
        SistemaPrueba(proveedorIa = proveedor)

    private fun tokenDe(sistema: SistemaPrueba, correo: String, rol: String? = null): String = runBlocking {
        val par = sistema.usuario.registrar(SolicitudRegistro(correo, "Clave-segura-1"))
        if (rol == null) return@runBlocking par.tokenAcceso
        val id = sistema.usuarios.buscarPorCorreo(correo)!!.id
        sistema.usuarios.actualizarRol(id, rol)
        sistema.tokens.emitirPar(id, rol).tokenAcceso
    }

    private suspend fun ApplicationTestBuilder.enviar(metodo: String, ruta: String, cuerpo: String? = null, token: String? = null): HttpResponse {
        val configurar: HttpRequestBuilder.() -> Unit = {
            token?.let { bearerAuth(it) }
            cuerpo?.let { contentType(ContentType.Application.Json); setBody(it) }
        }
        return when (metodo) {
            "GET" -> client.get(ruta, configurar)
            "POST" -> client.post(ruta, configurar)
            "PUT" -> client.put(ruta, configurar)
            "PATCH" -> client.patch(ruta, configurar)
            else -> client.delete(ruta, configurar)
        }
    }

    private fun HttpResponse.json(): JsonElement = runBlocking { json.parseToJsonElement(bodyAsText()) }
    private fun HttpResponse.objeto(): JsonObject = json().jsonObject
    private fun JsonObject.texto(campo: String) = this[campo]?.jsonPrimitive?.content

    private fun preguntaOpcionMultiple(skillId: UUID) = """
        {"skillId":"$skillId","tipo":"opcion_multiple","categoria":"tecnica","nivel":"junior",
         "enunciado":"¿Qué hace suspend?","respuestaIdeal":"Marca una función que puede suspenderse",
         "opciones":[{"texto":"Permite suspender sin bloquear el hilo","esCorrecta":true,"explicacion":"Correcto"},
                     {"texto":"Crea un hilo nuevo"},{"texto":"Bloquea el hilo actual"}]}
    """.trimIndent()

    @Test
    fun `solo un admin administra el banco de preguntas`() = testApplication {
        val sistema = sistemaCon()
        application { sistema.montar(this) }
        val usuario = tokenDe(sistema, "ana@ejemplo.com")

        assertEquals(HttpStatusCode.Unauthorized, enviar("GET", base).status)
        assertEquals(HttpStatusCode.Forbidden, enviar("GET", base, token = usuario).status)
        assertEquals(HttpStatusCode.Forbidden, enviar("POST", "$base/generar-ia", "{}", usuario).status)
    }

    @Test
    fun `ciclo completo crear, listar, editar, rechazar, aprobar y eliminar`() = testApplication {
        val sistema = sistemaCon()
        application { sistema.montar(this) }
        val admin = tokenDe(sistema, "admin@ejemplo.com", ROL_ADMIN)
        val (_, skillId) = sistema.crearCatalogo()

        val creada = enviar("POST", base, preguntaOpcionMultiple(skillId), admin)
        assertEquals(HttpStatusCode.Created, creada.status)
        val id = creada.objeto().texto("id")!!
        assertEquals("aprobada", creada.objeto().texto("estado"))
        assertEquals("Pregunta creada y aprobada", creada.objeto().texto("mensaje"))

        val lista = enviar("GET", "$base?estado=aprobada&tipo=opcion_multiple", token = admin).objeto()
        assertEquals("1", lista.texto("total"))

        val editada = enviar("PUT", "$base/$id", preguntaOpcionMultiple(skillId).replace("¿Qué hace suspend?", "¿Para qué sirve suspend?"), admin).objeto()
        assertEquals("pendiente", editada.texto("estado"))

        val rechazada = enviar("PATCH", "$base/$id/rechazar", """{"motivo":"Muy fácil"}""", admin).objeto()
        assertEquals("Muy fácil", rechazada.texto("motivoRechazo"))
        assertEquals("aprobada", enviar("PATCH", "$base/$id/aprobar", token = admin).objeto().texto("estado"))

        val eliminada = enviar("DELETE", "$base/$id", token = admin)
        assertEquals(HttpStatusCode.OK, eliminada.status)
        assertEquals("Pregunta eliminada", eliminada.objeto().texto("mensaje"))
        assertEquals("pregunta_no_encontrada", enviar("GET", "$base/$id", token = admin).objeto().texto("error"))
    }

    @Test
    fun `errores de validacion responden 400 con codigo y mensaje`() = testApplication {
        val sistema = sistemaCon()
        application { sistema.montar(this) }
        val admin = tokenDe(sistema, "admin@ejemplo.com", ROL_ADMIN)
        val (_, skillId) = sistema.crearCatalogo()

        val dosCorrectas = enviar("POST", base, preguntaOpcionMultiple(skillId).replace("\"Crea un hilo nuevo\"}", "\"Crea un hilo nuevo\",\"esCorrecta\":true}"), admin)
        assertEquals(HttpStatusCode.BadRequest, dosCorrectas.status)
        assertEquals("debe_haber_una_correcta", dosCorrectas.objeto().texto("error"))
        assertTrue(dosCorrectas.objeto().texto("mensaje")!!.isNotBlank())

        assertEquals("parametro_invalido", enviar("GET", "$base?pagina=uno", token = admin).objeto().texto("error"))
        assertEquals("id_invalido", enviar("GET", "$base/no-uuid", token = admin).objeto().texto("error"))
    }

    @Test
    fun `generar con IA crea preguntas pendientes y responde el contrato snake_case del panel`() = testApplication {
        val sistema = sistemaCon()
        application { sistema.montar(this) }
        val admin = tokenDe(sistema, "admin@ejemplo.com", ROL_ADMIN)
        val (cargoId, _) = sistema.crearCatalogo()
        val pedido = """{"cargo_id":"$cargoId","nivel":"senior","cantidad":2,"tipo":"abierta_texto","categoria":"blanda"}"""

        val respuesta = enviar("POST", "$base/generar-ia", pedido, admin)
        assertEquals(HttpStatusCode.Created, respuesta.status)
        assertEquals("2", respuesta.objeto().texto("preguntas_generadas"))
        val primera = respuesta.objeto()["preguntas"]!!.jsonArray.first().jsonObject
        assertEquals("pendiente", primera.texto("estado"))
        assertTrue(primera.texto("pregunta_id")!!.isNotBlank())

        // La ruta antigua sigue respondiendo igual, pero el proveedor de prueba devuelve el mismo lote: ya existe (D37).
        val repetida = enviar("POST", "/api/v1/admin/questions/generate-ai", pedido, admin)
        assertEquals(HttpStatusCode.OK, repetida.status)
        assertEquals("0", repetida.objeto().texto("preguntas_generadas"))
        assertEquals("2", repetida.objeto().texto("preguntas_descartadas"))
        val descartada = repetida.objeto()["descartadas"]!!.jsonArray.first().jsonObject
        assertTrue(descartada.texto("enunciado")!!.isNotBlank())
        assertEquals("pendiente", descartada["similar_a"]!!.jsonObject.texto("estado"))
        assertEquals("2", enviar("GET", "$base?generadaPorIa=true&estado=pendiente", token = admin).objeto().texto("total"))
    }

    @Test
    fun `similares y duplicadas avisan al panel sin bloquear`() = testApplication {
        val sistema = sistemaCon()
        application { sistema.montar(this) }
        val admin = tokenDe(sistema, "admin@ejemplo.com", ROL_ADMIN)
        val (cargoId, _) = sistema.crearCatalogo()
        val pedido = """{"cargo_id":"$cargoId","nivel":"senior","cantidad":2,"tipo":"abierta_texto","categoria":"blanda"}"""
        enviar("POST", "$base/generar-ia", pedido, admin)
        val ids = enviar("GET", "$base?generadaPorIa=true", token = admin).objeto()["elementos"]!!.jsonArray.map { it.jsonObject.texto("id")!! }

        // Distintas entre sí: ninguna aparece como parecida de la otra.
        val similares = enviar("GET", "$base/${ids[0]}/similares?umbral=0.8", token = admin)
        assertEquals(HttpStatusCode.OK, similares.status)
        assertEquals(0, similares.objeto()["similares"]!!.jsonArray.size)

        val duplicadas = enviar("GET", "$base/duplicadas?cargoId=$cargoId&nivel=senior&tipo=abierta_texto&categoria=blanda&umbral=0.5", token = admin)
        assertEquals(HttpStatusCode.OK, duplicadas.status)

        assertEquals(HttpStatusCode.BadRequest, enviar("GET", "$base/${ids[0]}/similares?umbral=0.1", token = admin).status)
        assertEquals(HttpStatusCode.BadRequest, enviar("GET", "$base/duplicadas?nivel=senior&tipo=abierta_texto&categoria=blanda", token = admin).status)
        assertEquals(HttpStatusCode.Forbidden, enviar("GET", "$base/duplicadas?cargoId=$cargoId", token = tokenDe(sistema, "u@ejemplo.com", "user")).status)
    }

    @Test
    fun `al agotar el tope mensual responde 429 con un codigo que el panel puede mostrar`() = testApplication {
        val proveedor = ProveedorIaGrabador(LoteLlmDePrueba.json(1, "abierta_texto"))
        // gpt-4o-mini con 100 + 200 tokens cuesta ~USD 0.000135: la primera llamada agota un tope de 0.0001.
        val sistema = SistemaPrueba(proveedorIa = proveedor, topeGastoGeneracionIaUsd = 0.0001)
        application { sistema.montar(this) }
        val admin = tokenDe(sistema, "admin@ejemplo.com", ROL_ADMIN)
        val (cargoId, _) = sistema.crearCatalogo()
        val pedido = """{"cargo_id":"$cargoId","nivel":"senior","cantidad":1,"tipo":"abierta_texto","categoria":"blanda"}"""

        // Lo que ve el panel en Costos IA es lo mismo que decide el 429 (D28): misma instancia, mismo reloj (el real).
        val antes = topeEnCostosIa(admin)
        assertFalse(antes["estaAgotado"]!!.jsonPrimitive.boolean)
        assertEquals(0.0, antes["gastadoUsd"]!!.jsonPrimitive.double, 0.0)

        assertEquals(HttpStatusCode.Created, enviar("POST", "$base/generar-ia", pedido, admin).status)
        val despues = topeEnCostosIa(admin)
        assertTrue(despues["estaAgotado"]!!.jsonPrimitive.boolean, "el panel ya sabe que la próxima da 429")
        assertEquals(0.000135, despues["gastadoUsd"]!!.jsonPrimitive.double, 1e-9)
        assertEquals(0.0, despues["restanteUsd"]!!.jsonPrimitive.double, 0.0, "nunca negativo")

        val agotado = enviar("POST", "$base/generar-ia", pedido, admin)
        assertEquals(HttpStatusCode.TooManyRequests, agotado.status)
        assertEquals("tope_generacion_ia_alcanzado", agotado.objeto().texto("error"))
        assertTrue(!agotado.objeto().texto("mensaje").isNullOrBlank())
        assertEquals(1, proveedor.solicitudes.size)
    }

    private suspend fun ApplicationTestBuilder.topeEnCostosIa(admin: String): JsonObject =
        enviar("GET", "/api/v1/admin/costos-ia", token = admin).objeto()["topeGeneracionPreguntas"]!!.jsonObject

    @Test
    fun `el limite por IP de generar-ia es comun a la ruta nueva y al alias y no lo gasta un no admin`() = testApplication {
        val proveedor = ProveedorIaGrabador(LoteLlmDePrueba.json(1, "abierta_texto"))
        val sistema = SistemaPrueba(
            proveedorIa = proveedor,
            limites = CONFIGURACION.ConfiguracionLimites(registrosPorIp = 1_000, recuperacionesPorIp = 1_000, generacionesIaPorIp = 1)
        )
        application { sistema.montar(this) }
        val admin = tokenDe(sistema, "admin@ejemplo.com", ROL_ADMIN)
        val usuario = tokenDe(sistema, "ana@ejemplo.com")
        val (cargoId, _) = sistema.crearCatalogo()
        val pedido = """{"cargo_id":"$cargoId","nivel":"senior","cantidad":1,"tipo":"abierta_texto","categoria":"blanda"}"""

        // Un no admin recibe 403 antes del límite: no consume el cupo de la IP.
        repeat(2) { assertEquals(HttpStatusCode.Forbidden, enviar("POST", "$base/generar-ia", pedido, usuario).status) }
        assertEquals(HttpStatusCode.Created, enviar("POST", "$base/generar-ia", pedido, admin).status)
        val alias = enviar("POST", "/api/v1/admin/questions/generate-ai", pedido, admin)
        assertEquals(HttpStatusCode.TooManyRequests, alias.status)
        assertEquals("demasiadas_solicitudes", alias.objeto().texto("error"))
        assertEquals(1, proveedor.solicitudes.size)
    }

    @Test
    fun `generar con un cargo inexistente responde 404 sin llamar al LLM`() = testApplication {
        val proveedor = ProveedorIaGrabador(LoteLlmDePrueba.json(1, "abierta_texto"))
        val sistema = sistemaCon(proveedor)
        application { sistema.montar(this) }
        val admin = tokenDe(sistema, "admin@ejemplo.com", ROL_ADMIN)

        val respuesta = enviar("POST", "$base/generar-ia", """{"cargo_id":"${UUID.randomUUID()}","nivel":"senior","cantidad":1}""", admin)
        assertEquals(HttpStatusCode.NotFound, respuesta.status)
        assertEquals("cargo_no_encontrado", respuesta.objeto().texto("error"))
        assertTrue(proveedor.solicitudes.isEmpty())
    }

    @Test
    fun `fallas del proveedor responden 503 o 502 sin detalles internos`() = testApplication {
        val sistema = sistemaCon(ProveedorIaGrabador(error = ErrorServicioExterno("provider_not_configured", "sin clave")))
        application { sistema.montar(this) }
        val admin = tokenDe(sistema, "admin@ejemplo.com", ROL_ADMIN)
        val (cargoId, _) = sistema.crearCatalogo()

        val respuesta = enviar("POST", "$base/generar-ia", """{"cargo_id":"$cargoId","nivel":"senior","cantidad":1}""", admin)
        assertEquals(HttpStatusCode.ServiceUnavailable, respuesta.status)
        assertEquals("provider_not_configured", respuesta.objeto().texto("error"))
    }

    @Test
    fun `una respuesta inutilizable del LLM responde 502 sin mostrarla`() = testApplication {
        val sistema = sistemaCon(ProveedorIaGrabador("texto que no es json con secreto-interno"))
        application { sistema.montar(this) }
        val admin = tokenDe(sistema, "admin@ejemplo.com", ROL_ADMIN)
        val (cargoId, _) = sistema.crearCatalogo()

        val respuesta = enviar("POST", "$base/generar-ia", """{"cargo_id":"$cargoId","nivel":"senior","cantidad":1}""", admin)
        assertEquals(HttpStatusCode.BadGateway, respuesta.status)
        assertEquals("provider_invalid_output", respuesta.objeto().texto("error"))
        assertFalse(respuesta.bodyAsText().contains("secreto-interno"))
    }

    @Test
    fun `el usuario ve solo preguntas aprobadas y sin la solucion`() = testApplication {
        val sistema = sistemaCon()
        application { sistema.montar(this) }
        val admin = tokenDe(sistema, "admin@ejemplo.com", ROL_ADMIN)
        val usuario = tokenDe(sistema, "ana@ejemplo.com")
        val (cargoId, skillId) = sistema.crearCatalogo()

        enviar("POST", base, preguntaOpcionMultiple(skillId), admin)
        enviar("POST", "$base/generar-ia", """{"cargo_id":"$cargoId","nivel":"senior","cantidad":2}""", admin)

        assertEquals(HttpStatusCode.Unauthorized, enviar("GET", "/api/v1/preguntas").status)
        val visibles = enviar("GET", "/api/v1/preguntas?cantidad=20", token = usuario).json().jsonArray
        assertEquals(1, visibles.size)
        val pregunta = visibles.single().jsonObject
        assertNull(pregunta["respuestaIdeal"])
        assertTrue(pregunta["opciones"]!!.jsonArray.all { it.jsonObject["esCorrecta"] == null })
        assertFalse(enviar("GET", "/api/v1/preguntas?skillId=$skillId", token = usuario).bodyAsText().contains("explicacion"))
    }

    @Test
    fun `la descarga para el usuario trae el feedback generico pero no la respuesta ideal`() = testApplication {
        val sistema = sistemaCon()
        application { sistema.montar(this) }
        val admin = tokenDe(sistema, "admin@ejemplo.com", ROL_ADMIN)
        val usuario = tokenDe(sistema, "ana@ejemplo.com")
        val (_, skillId) = sistema.crearCatalogo()

        val conFeedback = """
            {"skillId":"$skillId","tipo":"abierta_texto","categoria":"tecnica","nivel":"junior",
             "enunciado":"Explica qué es una corrutina","respuestaIdeal":"RESPUESTA-IDEAL-SECRETA",
             "rubrica":{"feedback_generico":{"correcto":"Bien explicado","malo":"Revisa el concepto"}}}
        """.trimIndent()
        val id = enviar("POST", base, conFeedback, admin).objeto().texto("id")!!
        assertEquals(HttpStatusCode.OK, enviar("PATCH", "$base/$id/aprobar", token = admin).status)

        val respuesta = enviar("GET", "/api/v1/preguntas?skillId=$skillId", token = usuario)
        val pregunta = respuesta.json().jsonArray.single().jsonObject
        val feedback = pregunta["feedbackGenerico"]!!.jsonObject
        assertEquals("Bien explicado", feedback.texto("correcto"))
        assertEquals("Revisa el concepto", feedback.texto("malo"))
        assertNull(feedback["medio"]?.takeIf { it !is kotlinx.serialization.json.JsonNull })
        assertFalse(respuesta.bodyAsText().contains("RESPUESTA-IDEAL-SECRETA"))
    }

    @Test
    fun `una pregunta sin feedback generico no trae el campo`() = testApplication {
        val sistema = sistemaCon()
        application { sistema.montar(this) }
        val admin = tokenDe(sistema, "admin@ejemplo.com", ROL_ADMIN)
        val usuario = tokenDe(sistema, "ana@ejemplo.com")
        val (_, skillId) = sistema.crearCatalogo()

        enviar("POST", base, preguntaOpcionMultiple(skillId), admin)
        val pregunta = enviar("GET", "/api/v1/preguntas?skillId=$skillId", token = usuario).json().jsonArray.single().jsonObject
        assertTrue(pregunta["feedbackGenerico"] == null || pregunta["feedbackGenerico"] is kotlinx.serialization.json.JsonNull)
    }
}
