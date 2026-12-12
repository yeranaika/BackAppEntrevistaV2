"""
Genera la documentación de la API (API.md) y la colección y el entorno de Postman desde una sola definición.

    python docs/documentacion/GENERAR_DOCUMENTACION.py
    python docs/documentacion/GENERAR_DOCUMENTACION.py --probar URL CORREO CONTRASENA CORREO_ADMIN CONTRASENA_ADMIN

Al agregar o cambiar un endpoint, editar CARPETAS y volver a ejecutar: API.md y Postman quedan iguales.

Cada request define su método, ruta, autenticación, body de ejemplo y qué variables guarda de la respuesta.
Con eso se generan los scripts de Postman (pm.collectionVariables.set) y también el modo --probar,
que recorre las requests en orden contra el servidor para comprobar que la colección funciona.
Las requests marcadas como `omitir_en_prueba` cuestan dinero, mandan correos o borran la cuenta.
"""
import json
import os
import re
import sys
import time
import urllib.error
import urllib.request
import uuid

CARPETA = os.path.dirname(os.path.abspath(__file__))
CARPETA_POSTMAN = os.path.join(CARPETA, "postman")
CODIGO_FUENTE = os.path.join(CARPETA, "..", "..", "src", "main", "kotlin")
NOMBRE = "EntrevistaAPP API"

# ─── Variables de la colección ───────────────────────────────────────────────
VARIABLES = {
    "baseUrl": "http://localhost:8080",
    "correo": "usuario.prueba@ejemplo.com",
    "contrasena": "Clave-segura-1",
    "correoAdmin": "admin@ejemplo.com",
    "contrasenaAdmin": "Clave-segura-1",
    "accessToken": "", "refreshToken": "", "adminToken": "",
    "usuarioId": "", "cargoId": "", "nombreCargo": "", "skillId": "", "preguntaId": "",
    "sesionId": "", "preguntaSesionId": "", "opcionId": "",
    "practicaId": "", "preguntaPracticaId": "", "opcionPracticaId": "",
    "intentoId": "", "preguntaNivelacionId": "", "opcionNivelacionId": "",
    "testNivelacionId": "", "pruebaId": "", "preguntaAppId": "", "opcionAppId": "",
    "versionConsentimiento": "", "codigoPremium": "",
}

USUARIO, ADMIN, PUBLICA = "usuario", "admin", "publica"


def req(nombre, metodo, ruta, auth=USUARIO, body=None, desc="", guarda=None, consulta=None,
        espera=None, omitir_en_prueba=False):
    """guarda: {variable: (expresión JS sobre `j`, función Python sobre el JSON)}"""
    return dict(nombre=nombre, metodo=metodo, ruta=ruta, auth=auth, body=body, desc=desc.strip(),
                guarda=guarda or {}, consulta=consulta or [], espera=espera or [200], omitir=omitir_en_prueba)


def primero_de_alternativas(lista, campo_id, campo_opciones, campo_opcion_id):
    """Para el modo --probar: la primera pregunta de la lista y su primera opción (vacía si es abierta)."""
    if not lista:
        return "", ""
    p = lista[0]
    opciones = p.get(campo_opciones) or []
    return p.get(campo_id, ""), (opciones[0].get(campo_opcion_id, "") if opciones else "")


CARPETAS = [
    ("00 · Sistema", "Estado del servicio.", [
        req("Salud", "GET", "/health", PUBLICA, desc="""
Liveness del proceso: responde `200` en JSON mientras el servidor siga vivo, aunque una dependencia o el modelo de visión no estén disponibles. Incluye `modeloDivlara: { version, cargado, error? }` (campo `error` solo cuando existen los artefactos y falla su carga). Ejemplo sin artefactos: `{"status":"OK","modeloDivlara":{"version":"divlara-e14-mlp","cargado":false}}`. No usar como healthcheck de disponibilidad. Contrato de inferencia del modelo guía E14: `models/divlara-e14-mlp/MANIFIESTO.json`."""),
        req("Disponibilidad", "GET", "/ready", PUBLICA, desc="""
Responde `503 {\"status\":\"warming\"}` durante el calentamiento HTTP Freemium y `200 {\"status\":\"ready\"}` al terminar. Configura el healthcheck de Railway para consultar esta ruta."""),
    ]),
    ("01 · Autenticación", "Registro, login con correo o Google, rotación y cierre de sesión. "
     "Los requests de login guardan `accessToken` y `refreshToken` automáticamente.", [
        req("Registrar usuario", "POST", "/auth/register", PUBLICA,
            body={"email": "{{correo}}", "password": "{{contrasena}}", "nombre": "Usuario Prueba", "nivelExperiencia": "junior", "area": "TI"},
            espera=[201, 409],
            guarda={"accessToken": ("j.accessToken", lambda j: j.get("accessToken")), "refreshToken": ("j.refreshToken", lambda j: j.get("refreshToken"))},
            desc="""
Crea la cuenta (contraseña Argon2id, mínimo 8 caracteres) y devuelve tokens.
Errores con el formato antiguo que lee Android: `409 {"error":"email_in_use"}` y `422 {"error":"<código>"}` (ej. `area_invalida`, `nivel_experiencia_invalido`, `invalid_country`, `invalid_birthdate`).
Valores válidos de `area` (exactos, como los envía la app): `TI`, `Desarollador`, `Analista`, `Administracion`, `Otra área`, `Ventas / Comercial`, `Finanzas`, `RRHH / Personas`, `Diseño / UX`, `Operaciones / Logística`. Otro valor → `area_invalida`.
Límite: 30 registros cada 10 minutos por IP → `429 demasiadas_solicitudes`."""),
        req("Login", "POST", "/auth/login", PUBLICA, body={"email": "{{correo}}", "password": "{{contrasena}}"},
            guarda={"accessToken": ("j.accessToken", lambda j: j.get("accessToken")), "refreshToken": ("j.refreshToken", lambda j: j.get("refreshToken"))},
            desc="""
Devuelve `accessToken` (JWT, 15 min) y `refreshToken` (15 días).
`401 bad_credentials`; tras 5 contraseñas incorrectas el correo queda bloqueado 15 min → `429 demasiados_intentos`."""),
        req("Login admin", "POST", "/auth/login", PUBLICA, body={"email": "{{correoAdmin}}", "password": "{{contrasenaAdmin}}"},
            guarda={"adminToken": ("j.accessToken", lambda j: j.get("accessToken"))},
            desc="Igual que Login, pero guarda el token en `adminToken`. La cuenta debe tener rol `admin` (se asigna desde Administración de usuarios o en la BD)."),
        req("Renovar tokens", "POST", "/auth/refresh", PUBLICA, body={"refreshToken": "{{refreshToken}}"},
            guarda={"accessToken": ("j.accessToken", lambda j: j.get("accessToken")), "refreshToken": ("j.refreshToken", lambda j: j.get("refreshToken"))},
            desc="Rota el refresh token (el anterior deja de servir). Reusar uno ya rotado revoca todas las sesiones del usuario → `401`."),
        req("Login con Google (Android)", "POST", "/auth/google", PUBLICA, body={"idToken": "<id token de Google>"}, omitir_en_prueba=True,
            desc="Recibe el `idToken` que obtiene la app con Google Sign-In y devuelve los tokens de la API."),
        req("Login con Google (web)", "GET", "/auth/google/start", PUBLICA, omitir_en_prueba=True,
            desc="Redirige al consentimiento de Google; al volver (`/auth/google/callback`) entrega los tokens. Abrir en el navegador, no en Postman."),
    ]),
    ("02 · Contraseña", "Recuperación por código enviado al correo y cambio desde el perfil.", [
        req("Olvidé mi contraseña", "POST", "/auth/forgot-password", PUBLICA, body={"correo": "{{correo}}"}, omitir_en_prueba=True,
            desc="⚠️ Envía un correo real. Responde lo mismo exista o no la cuenta. Límite: 5 cada 15 min por IP."),
        req("Restablecer con código", "POST", "/auth/reset-password", PUBLICA,
            body={"correo": "{{correo}}", "codigo": "123456", "nuevaContrasena": "Otra-clave-segura-2"}, omitir_en_prueba=True,
            desc="Valida el código de 6 dígitos (15 min, intentos limitados) y cambia la contraseña; cierra las demás sesiones."),
        req("Cambiar contraseña", "POST", "/auth/change-password", USUARIO,
            body={"contrasenaActual": "{{contrasena}}", "nuevaContrasena": "{{contrasena}}"}, espera=[200, 400],
            desc="Requiere la contraseña actual. `400` si la nueva es igual a la actual o no cumple el mínimo.\nEl ejemplo usa **la misma** contraseña a propósito (responde `400`) para no cambiar la de la variable `contrasena`. Para cambiarla de verdad: poner otra en `nuevaContrasena` y luego actualizar la variable `contrasena`."),
    ]),
    ("03 · Cuenta y perfil", "", [
        req("Mi cuenta", "GET", "/me", guarda={"usuarioId": ("j.id", lambda j: j.get("id"))},
            desc="Cuenta + perfil + cargo meta. Guarda `usuarioId`."),
        req("Actualizar cuenta", "PUT", "/me", body={"nombre": "Usuario Prueba", "idioma": "es", "telefono": "+56912345678", "fechaNacimiento": "1998-05-20", "genero": "otro"}),
        req("Mi perfil", "GET", "/me/perfil", espera=[200, 404]),
        req("Actualizar perfil", "PUT", "/me/perfil", desc="Valores válidos de `area` (exactos, como los envía la app): `TI`, `Desarollador`, `Analista`, `Administracion`, `Otra área`, `Ventas / Comercial`, `Finanzas`, `RRHH / Personas`, `Diseño / UX`, `Operaciones / Logística`. Otro valor → `area_invalida`.", body={"nivelExperiencia": "junior", "area": "TI", "pais": "CL", "notaObjetivos": "Conseguir mi primer trabajo"}),
        req("Eliminar mi cuenta", "DELETE", "/cuenta", body={"confirmar": "eliminar"}, omitir_en_prueba=True,
            desc="⚠️ Borrado definitivo de la cuenta y todos sus datos. Requiere `{\"confirmar\": \"eliminar\"}`. "
                 "Solo se conserva el registro de consentimiento (versión, alcances, fechas y correo, sin la IP) durante 5 años "
                 "desde el borrado, como prueba (D38); después una tarea diaria lo borra."),
    ]),
    ("04 · Onboarding y objetivo", "", [
        req("Onboarding (Android)", "PUT", "/perfil/objetivo", body={"area": "TI", "metaCargo": "Backend Developer", "nivel": "jr"},
            desc="Área, cargo meta y nivel (acepta `jr|mid|sr` o `junior|semisenior|senior`). Valores válidos de `area` (exactos, como los envía la app): `TI`, `Desarollador`, `Analista`, `Administracion`, `Otra área`, `Ventas / Comercial`, `Finanzas`, `RRHH / Personas`, `Diseño / UX`, `Operaciones / Logística`. Otro valor → `area_invalida`."),
        req("Onboarding", "POST", "/onboarding", body={"area": "TI", "nivelExperiencia": "junior", "nombreCargo": "Backend Developer", "descripcionObjetivo": "Primer empleo"}),
        req("Ver onboarding", "GET", "/onboarding"),
        req("Estado del onboarding", "GET", "/onboarding/status"),
        req("Mi objetivo", "GET", "/me/objetivo", espera=[200, 404]),
        req("Cambiar objetivo", "PUT", "/me/objetivo", body={"nombreCargo": "Backend Developer", "sector": "tecnologia"}),
        req("Borrar objetivo", "DELETE", "/me/objetivo", omitir_en_prueba=True, desc="Desactiva el cargo meta (la entrevista y la práctica lo usan por defecto)."),
    ]),
    ("05 · Consentimientos y documentos legales", "", [
        req("Texto vigente", "GET", "/consent/current", PUBLICA, guarda={"versionConsentimiento": ("j.version", lambda j: j.get("version"))}),
        req("Aceptar consentimiento", "POST", "/me/consent", body={"version": "{{versionConsentimiento}}", "alcances": {"estadisticas_uso": True, "marketing": False}},
            espera=[201], desc="`404 version_no_encontrada` si la versión no existe. Un consentimiento nuevo revoca el anterior. "
                               "Solo cuentan los alcances que ofrece la versión (`estadisticas_uso`, `marketing` y `analisis_conducta_camara` en la v1.1): "
                               "una clave que no ofrece (por ejemplo `analytics`) se descarta sin error y el mapa `alcances` de la respuesta solo trae "
                               "los que ofrece. Tomar el estado de esa respuesta, no de lo enviado (D35). El permiso de cámara se registra aparte, "
                               "con la misma versión y los alcances que ya tenía la persona. **Permiso de cámara (D38):** si el pedido no trae la clave "
                               "`analisis_conducta_camara`, se conserva la que tenía la persona (la pantalla general y la de Perfil no la editan); "
                               "`analisis_conducta_camara: false` lo retira y borra lo medido con la cámara, igual que pasar de una versión sin el permiso "
                               "aparte (v1.0) a una que lo ofrece sin aceptarlo."),
        req("Mi consentimiento", "GET", "/me/consent/latest", espera=[200, 204]),
        req("Revocar consentimiento", "POST", "/me/consent/revoke", espera=[200, 404],
            desc="Retirar el consentimiento retira también el permiso de cámara: se borra lo medido con ella en todo lo de la persona "
                 "(métricas de video, predicciones de la simulación, resumen de sus llamadas en vivo y el puntaje corporal de sus reportes) (D38). "
                 "Se borra siempre, también si responde `404` porque no había uno vigente: así un reintento vuelve a borrar."),
        req("EULA vigente", "GET", "/api/v1/legal/eula", PUBLICA),
        req("Versiones del EULA", "GET", "/api/v1/legal/versions", PUBLICA),
        req("Términos de servicio", "GET", "/api/v1/legal/terms", PUBLICA),
        req("Política de privacidad", "GET", "/api/v1/legal/privacy", PUBLICA),
        req("Publicar versión del EULA (admin)", "POST", "/api/v1/legal/admin/eula", ADMIN,
            body={"version": "2.0.0", "title": "EULA", "body": "Texto", "alcances": ["estadisticas_uso", "marketing", "analisis_conducta_camara"]}, omitir_en_prueba=True, espera=[201, 409],
            desc="⚠️ Cambia el texto vigente para todos los usuarios. Alias: `POST /admin/consent/text`. `alcances` son las opciones "
                 "que la persona puede aceptar (sin ellas, una versión nueva no ofrece ninguna). `409 version_con_aceptaciones` si cambia "
                 "el título, el cuerpo o los alcances de una versión que alguien ya aceptó; republicarla igual solo la deja vigente (D35)."),
    ]),
    ("06 · Recordatorios", "", [
        req("Guardar preferencias", "PUT", "/recordatorios/preferencias",
            body={"diasSemana": ["LUN", "MIE", "VIE"], "hora": "20:30", "tipoPractica": "entrevista", "habilitado": True},
            desc="Días `LUN..DOM` (también acepta nombres completos), hora `HH:mm`, `tipoPractica` hasta 32 caracteres."),
        req("Ver preferencias", "GET", "/recordatorios/preferencias", desc="`404 recordatorio_no_configurado` si nunca se guardaron."),
    ]),
    ("07 · Suscripción (billing)", "JSON en snake_case (contrato de Android).", [
        req("Estado de la suscripción", "GET", "/billing/status",
            desc="`is_premium`, `plan`, `source` (`google` | `interna`), `status`, `start_at` y `expires_at` (ms epoch). "
                 "A un premium con IA activa le suma `reportes_ia_limite`, `reportes_ia_restantes` (0 a límite) y "
                 "`reportes_ia_renovacion` (ms epoch del inicio del mes siguiente, UTC): los reportes con IA que le quedan "
                 "en el mes, contados como la reserva (D29). A un usuario gratis no le llegan."),
        req("Crear código premium (admin)", "POST", "/billing/admin/codes", ADMIN,
            body={"days": 30, "label": "postman", "max_uses": 1, "license_type": "PROM"}, espera=[201],
            guarda={"codigoPremium": ("j.code", lambda j: j.get("code"))}, desc="`license_type`: PROM, INST o GOOG."),
        req("Canjear código", "POST", "/billing/code/redeem", body={"code": "{{codigoPremium}}"}, espera=[200, 400],
            desc="Atómico: nunca supera `max_uses`. Responde el mismo estado que `GET /billing/status` (con el cupo de "
                 "reportes con IA, D29) más `mensaje`. `400 codigo_invalido_o_expirado`."),
        req("Verificar compra de Google Play", "POST", "/billing/google/verify",
            body={"product_id": "premium_mensual", "purchase_token": "<token de Google Play>", "purchase_time": 1735689600000}, omitir_en_prueba=True,
            desc="Un token pertenece a una sola cuenta (`409 compra_ya_registrada`). Si Google dice que la pagó otra cuenta "
                 "de la app (`obfuscatedExternalAccountId` distinto del SHA-256 del id de la cuenta), también "
                 "`409 compra_ya_registrada` (D27); sin ese dato decide el dueño del token. Google caído → `503`. "
                 "Con `GOOGLE_PLAY_BILLING_MOCK=true` se simula."),
    ]),
    ("08 · Mercado laboral", "Catálogo público de cargos y skills (caché Redis: cargos 6 h, matriz 12 h; crear un cargo invalida la caché). Las tendencias se sincronizan solas cada 7 días desde JSearch → Remotive → Arbeitnow → dataset de contingencia. La administración es solo para admin.", [
        req("Crear cargo (admin)", "POST", "/admin/market/cargos", ADMIN,
            body={"nombre": "Cargo Postman {{$timestamp}}", "area": "backend", "descripcion": "Creado desde Postman", "nivelBase": "junior", "autoGenerateSkills": False},
            espera=[201], guarda={"cargoId": ("j.cargo.cargoId", lambda j: j["cargo"]["cargoId"]), "nombreCargo": ("j.cargo.nombre", lambda j: j["cargo"]["nombre"])},
            desc="Con `autoGenerateSkills: true` arma los requisitos desde las APIs de empleo (⚠️ consume cuota)."),
        req("Cargos", "GET", "/api/v1/cargos", PUBLICA, desc="Alias antiguo: `GET /market/cargos`."),
        req("Matriz de skills del cargo", "GET", "/api/v1/cargos/{{cargoId}}/skills", PUBLICA),
        req("Skills en tendencia", "GET", "/api/v1/skills/trending", PUBLICA, consulta=[("categoria", "tecnica"), ("limit", "10")]),
        req("Skills por demanda", "GET", "/market/skills", PUBLICA,
            guarda={"skillId": ("j.length ? j[0].skillId : ''", lambda j: j[0]["skillId"] if j else "")}),
        req("Historial de una skill", "GET", "/market/skills/{{skillId}}/tendencias", PUBLICA, espera=[200, 400, 404]),
        req("Sincronizar tendencias (admin)", "POST", "/admin/market/sync-trends", ADMIN, omitir_en_prueba=True,
            desc="⚠️ Llama a las APIs de empleo (consume cuota). Corre sola cada 7 días."),
        req("Regenerar requisitos de un cargo (admin)", "POST", "/admin/market/cargos/{{cargoId}}/generate-requirements", ADMIN, omitir_en_prueba=True,
            desc="⚠️ Consume cuota de las APIs de empleo. `POST /admin/market/cargos/generate-all` hace lo mismo con todos."),
        req("Regenerar requisitos de todos los cargos (admin)", "POST", "/admin/market/cargos/generate-all", ADMIN, omitir_en_prueba=True,
            desc="⚠️ Consume cuota de las APIs de empleo por cada cargo."),
    ]),
    ("09 · Banco de preguntas", "Administración (solo admin) y lectura para usuarios.", [
        req("Crear pregunta de alternativas (admin)", "POST", "/api/v1/admin/preguntas", ADMIN,
            body={"cargoId": "{{cargoId}}", "tipo": "opcion_multiple", "categoria": "tecnica", "nivel": "junior",
                  "enunciado": "¿Qué hace la palabra clave suspend en Kotlin? {{$timestamp}}",
                  "opciones": [{"texto": "Permite suspender sin bloquear el hilo", "esCorrecta": True, "explicacion": "Las corrutinas se suspenden sin bloquear"},
                               {"texto": "Crea un hilo nuevo"}, {"texto": "Bloquea el hilo actual"}]},
            espera=[201], guarda={"preguntaId": ("j.id", lambda j: j.get("id"))},
            desc="Nace aprobada. Opción múltiple: 2 a 6 opciones y exactamente una correcta. Requiere `cargoId` o `skillId`."),
        req("Crear otra pregunta de alternativas (admin)", "POST", "/api/v1/admin/preguntas", ADMIN,
            body={"cargoId": "{{cargoId}}", "tipo": "opcion_multiple", "categoria": "tecnica", "nivel": "junior",
                  "enunciado": "¿Qué diferencia a val de var? {{$timestamp}}",
                  "opciones": [{"texto": "val no se puede reasignar", "esCorrecta": True}, {"texto": "No hay diferencia"}]}, espera=[201]),
        req("Crear pregunta abierta (admin)", "POST", "/api/v1/admin/preguntas", ADMIN,
            body={"cargoId": "{{cargoId}}", "tipo": "abierta_texto", "categoria": "tecnica", "nivel": "junior",
                  "enunciado": "Explica qué es una corrutina {{$timestamp}}",
                  "respuestaIdeal": "Una corrutina se suspende sin bloquear el hilo. 1) Se lanza en un scope. 2) Se suspende en un punto de suspensión. 3) Se reanuda después.",
                  "rubrica": {"criterios": ["explica_suspension"], "palabras_clave": ["corrutina", "hilo"]}}, espera=[201],
            desc="Las abiertas necesitan `respuestaIdeal` o `rubrica`. Las `palabras_clave` de la rúbrica las usa el motor freemium. "
                 "**Formato de la respuesta ideal (D40)**, el que ordena la app en la tarjeta: técnica, una frase de resumen y los pasos "
                 "`1) 2) 3)`; blanda, `S: … T: … A: … R: …` (letras en mayúscula, en ese orden, con dos puntos y un espacio). Sin encabezados "
                 "como `Respuesta ideal:`. El backend guarda el texto tal cual; si no sigue el formato, la app lo muestra como párrafo."),
        req("Crear pregunta de comportamiento (admin)", "POST", "/api/v1/admin/preguntas", ADMIN,
            body={"cargoId": "{{cargoId}}", "tipo": "abierta_texto", "categoria": "blanda", "nivel": "junior",
                  "enunciado": "Cuéntame de un conflicto en tu equipo {{$timestamp}}",
                  "respuestaIdeal": "S: Dos compañeros discutían por el diseño. T: Debía destrabar la decisión. A: 1) Los escuché por separado. 2) Propuse criterios comunes. R: Se eligió un diseño y el equipo siguió avanzando."}, espera=[201]),
        req("Listar preguntas (admin)", "GET", "/api/v1/admin/preguntas", ADMIN,
            consulta=[("estado", "aprobada"), ("cargoId", "{{cargoId}}"), ("pagina", "1"), ("tamano", "20")],
            desc="Filtros: estado, tipo, categoria, nivel, skillId, cargoId, paraCargoId (del cargo o sin cargo: lo que cuenta la cobertura, D26), generadaPorIa, pagina, tamano."),
        req("Ver pregunta (admin)", "GET", "/api/v1/admin/preguntas/{{preguntaId}}", ADMIN),
        req("Preguntas parecidas a una (admin)", "GET", "/api/v1/admin/preguntas/{{preguntaId}}/similares", ADMIN,
            consulta=[("umbral", "0.8")],
            desc="D37. Aprobadas y pendientes del mismo skill (o cargo), tipo, categoría y nivel cuyo enunciado se parece a esta "
            "pregunta, de mayor a menor (`similitud` 0 a 1, hasta 5). `umbral` 0.5 a 1 (por defecto `UMBRAL_SIMILITUD_PREGUNTAS`, 0.80); "
            "`400 umbral_invalido`. Solo mide palabras compartidas: una paráfrasis con otro vocabulario no aparece. No llama al LLM."),
        req("Posibles preguntas duplicadas (admin)", "GET", "/api/v1/admin/preguntas/duplicadas", ADMIN,
            consulta=[("cargoId", "{{cargoId}}"), ("nivel", "junior"), ("tipo", "abierta_texto"), ("categoria", "tecnica"), ("umbral", "0.8")],
            desc="D37. Grupos de preguntas parecidas entre sí dentro de un alcance (hasta las 200 más recientes). Exige `skillId` o "
            "`cargoId` más `nivel`, `tipo` y `categoria` (`400` si falta alguno) para no cruzar todo el banco. Cada grupo trae "
            "`preguntas` (`id`, `enunciado`, `estado`, `vecesUsada`) y `similitudMaxima`. Para dejar una, `PATCH .../rechazar` con "
            "`motivo: \"duplicada\"` (la usada no se puede borrar)."),
        req("Aprobar pregunta (admin)", "PATCH", "/api/v1/admin/preguntas/{{preguntaId}}/aprobar", ADMIN,
            desc="D37: la respuesta de crear, editar y aprobar trae `similares` (mismo formato que `/similares`, vacío si no hay): "
            "solo avisa, nunca bloquea. En el resto de las rutas `similares` va vacío."),
        req("Editar pregunta (admin)", "PUT", "/api/v1/admin/preguntas/{{preguntaId}}", ADMIN,
            body={"cargoId": "{{cargoId}}", "tipo": "opcion_multiple", "categoria": "tecnica", "nivel": "junior",
                  "enunciado": "¿Para qué sirve suspend en Kotlin?",
                  "opciones": [{"texto": "Suspender sin bloquear el hilo", "esCorrecta": True}, {"texto": "Crear un hilo"}]},
            omitir_en_prueba=True, desc="Reemplaza el contenido; la pregunta vuelve a quedar pendiente de revisión (y su traza de IA, si la tiene, a `pendiente_revision` sin revisor)."),
        req("Borrar pregunta (admin)", "DELETE", "/api/v1/admin/preguntas/{{preguntaId}}", ADMIN, omitir_en_prueba=True,
            desc="Solo si nunca se usó en una prueba; si no, conviene rechazarla."),
        req("Rechazar pregunta (admin)", "PATCH", "/api/v1/admin/preguntas/{{preguntaId}}/rechazar", ADMIN, body={"motivo": "Muy fácil"}, omitir_en_prueba=True,
            desc="Deja la pregunta fuera de las pruebas. `PUT /api/v1/admin/preguntas/{id}` edita (vuelve a pendiente) y `DELETE` borra si nunca se usó."),
        req("Generar preguntas con IA (admin)", "POST", "/api/v1/admin/preguntas/generar-ia", ADMIN,
            body={"cargo_id": "{{cargoId}}", "nivel": "junior", "cantidad": 2, "tipo": "abierta_texto", "categoria": "tecnica",
                  "modelo": "gpt-4o-mini", "usar_mercado": True},
            omitir_en_prueba=True, desc="⚠️ Llama al LLM (cuesta). Las preguntas nacen pendientes de revisión. Máximo 10. "
            "`429 tope_generacion_ia_alcanzado` si el gasto del mes (UTC, todos los admins, fallidas incluidas) llegó a "
            "`LIMITE_GASTO_GENERACION_IA_MENSUAL_USD` (5 USD por defecto; `0` la desactiva): se revisa antes de llamar al LLM y "
            "el mensaje dice cuándo se repone. `429 demasiadas_solicitudes` tras 30 generaciones en 60 min desde la misma IP "
            "(`LIMITE_GENERACIONES_IA_POR_IP`, contador común con el alias). "
            "Con cargo o skill y `usar_mercado` (por defecto `true`), el prompt lleva lo que piden las ofertas de empleo reales "
            "de ese cargo (D26): las que dejó la sincronización semanal o, si no hay, una búsqueda de hasta 6 s. La respuesta "
            "trae `contexto_mercado` (`usado`, `ofertas_analizadas`, `fuentes`, `skills_frecuentes`, `fragmentos`, o `motivo` "
            "y `mensaje` si no se usaron). "
            "D37: las que se parecen (palabras compartidas >= `UMBRAL_SIMILITUD_PREGUNTAS`, 0.80; `0` lo apaga) a una aprobada o "
            "pendiente del mismo skill/cargo, tipo, categoría y nivel, o a otra del mismo lote, no se guardan: vienen en `descartadas` "
            "(`enunciado` y `similar_a` con `id`, `enunciado`, `estado`, `similitud`) y se cuentan en `preguntas_descartadas`; "
            "se cobran igual. Si todas se descartan responde `200` con `preguntas: []` en vez de `201`. El prompt lleva hasta 30 "
            "enunciados existentes para que la IA no los repita."),
        req("Preguntas sin feedback genérico completo (admin)", "GET", "/api/v1/admin/preguntas/feedback-generico", ADMIN,
            desc="`pendientes`: preguntas no rechazadas a las que les falta alguno de los tres textos de "
            "`rubrica.feedback_generico` (`correcto`, `medio`, `malo`, D36). No llama al LLM."),
        req("Completar feedback genérico con IA (admin)", "POST", "/api/v1/admin/preguntas/feedback-generico/completar", ADMIN,
            body={"modelo": "gpt-4o-mini", "limite": 10, "pregunta_ids": [], "sobrescribir": False},
            omitir_en_prueba=True, desc="⚠️ Llama al LLM (cuesta). La IA escribe el feedback correcto, medio y malo de las `limite` "
            "(1 a 50) preguntas más antiguas que no lo tienen completo, o de las de `pregunta_ids` (hasta 50). Manda 10 por llamada. "
            "Solo agrega los niveles que faltan; con `sobrescribir: true` reemplaza los tres. No cambia el estado de la pregunta. "
            "Usa el mismo tope mensual de gasto y límite por IP que `generar-ia`, y cada llamada queda en Costos IA. Respuesta: "
            "`actualizadas`, `omitidas` (la IA no devolvió los tres textos válidos: siguen pendientes), `pendientes`, `llamadas_ia`, "
            "`costo_usd`, `pregunta_ids` y `detenido_por` (código del error que cortó el proceso a mitad de camino; lo anterior "
            "quedó guardado). Para todo el banco, repetir hasta `pendientes: 0`. La rúbrica de crear/editar acepta el mismo objeto "
            "`feedback_generico` (`400 feedback_generico_invalido`)."),
        req("Cobertura del banco frente al mercado (admin)", "GET", "/api/v1/admin/preguntas/cobertura", ADMIN,
            consulta=[("cargoId", "{{cargoId}}"), ("minimo", "5")],
            desc="Por cada cargo activo (o solo `cargoId`), las skills que pide el mercado con las preguntas aprobadas y "
            "pendientes que le sirven, por nivel, y cuántas faltan para llegar a `minimo` aprobadas (1 a 50, por defecto 5). "
            "Sirve para generar con IA justo lo que falta (D26). No llama al LLM ni a las APIs de empleo."),
        req("Preguntas para usuarios", "GET", "/api/v1/preguntas", consulta=[("cargoId", "{{cargoId}}"), ("cantidad", "5")],
            desc="Solo aprobadas y sin la solución."),
    ]),
    ("10 · Entrevista", "Simulación pregunta a pregunta.\n\n- Una sola entrevista en curso por usuario (`409 entrevista_en_progreso`); una abandonada más de 2 h se cancela sola.\n- Preguntas aprobadas del nivel pedido: primero las del cargo, luego las de sus skills, luego generales; 60 % técnicas y 40 % blandas; evita repetir las de las últimas 3 entrevistas.\n- Cada pregunta guarda una copia fija (enunciado, tipo, opciones, respuesta ideal y rúbrica): editar o borrar el banco no cambia una entrevista rendida ni su reporte.\n- La corrección se muestra recién al terminar. Las entrevistas de otro usuario responden `404`.", [
        req("Iniciar entrevista", "POST", "/api/v1/entrevistas", body={"cargoId": "{{cargoId}}", "nivel": "junior", "cantidadPreguntas": 3},
            espera=[201], guarda={"sesionId": ("j.sesionId", lambda j: j.get("sesionId"))},
            desc="Sin `cargoId` acepta `cargo` (nombre) o usa el objetivo del onboarding. `409 entrevista_en_progreso`, `409 preguntas_insuficientes`. "
            "La app Android (`POST /api/prueba-practica/front` con `ENT`) reemplaza la entrevista en curso en vez de responder 409, "
            "pero solo si la nueva se crea: con `409 preguntas_insuficientes` la anterior sigue en curso."),
        req("Entrevista en curso", "GET", "/api/v1/entrevistas/actual", espera=[200, 204]),
        req("Siguiente pregunta", "GET", "/api/v1/entrevistas/{{sesionId}}/siguiente", espera=[200, 204],
            guarda={"preguntaSesionId": ("j.preguntaSesionId", lambda j: j.get("preguntaSesionId")),
                    "opcionId": ("(j.opciones && j.opciones.length) ? j.opciones[0].opcionId : ''",
                                 lambda j: (j.get("opciones") or [{}])[0].get("opcionId", ""))}),
        req("Responder pregunta", "POST", "/api/v1/entrevistas/{{sesionId}}/respuestas",
            body={"preguntaSesionId": "{{preguntaSesionId}}", "opcionId": "{{opcionId}}", "texto": "Una corrutina se suspende sin bloquear el hilo."},
            desc="En alternativas se usa `opcionId`; en abiertas y de video `texto` (`videoClipUrl` se acepta pero se ignora: no se guardan clips, D37). Cada pregunta se responde una vez."),
        req("Enviar métricas de video", "POST", "/api/v1/entrevistas/{{sesionId}}/metricas",
            body={"metricas": [{"timestampMs": 0, "contactoVisual": 80.5, "postura": 70},
                               {"timestampMs": 500, "contactoVisual": 78, "postura": 72, "gestos": {"toca_cara": 0, "mirada_fuera": 0.25}},
                               {"timestampMs": 1000}]},
            espera=[201], desc="Lote de 1 a 300 métricas (puntajes 0-100; un campo ausente = sin evidencia). Idempotente: una métrica por `timestampMs` de la sesión; `insertadas` cuenta solo las nuevas (un lote reenviado responde 0). Sin emociones (RNF10): `expresion` se ignora y de `gestos` solo se guardan conductas observables (toca_cara, manos_visibles, gesticula_manos, movimiento_cabeza, cabeza_inclinada, mirada_fuera, rostro_visible). Cada métrica guarda además `versionModelo` definido por el backend (RNF08; cualquier valor enviado por el cliente se ignora). Contrato del modelo guía DivLara (`divlara-e14-mlp`): ver `models/divlara-e14-mlp/MANIFIESTO.json`. "
                 "**Permiso de cámara (D38):** si la versión del consentimiento de la persona ofrece `analisis_conducta_camara` y no lo aceptó, "
                 "responde `201` con `insertadas: 0` y no guarda nada (la práctica sigue sin cámara)."),
        req("Predecir conductas observables (DivLara E14)", "POST", "/api/v1/vision/predecir",
            body={"features": [0.0, 0.0]},
            espera=[200, 400, 403, 503], omitir_en_prueba=True,
            desc="El backend no carga el modelo: valida sesión y entrada y reenvía la solicitud al **motor de inferencia** (`MOTOR_ENDPOINT`, por defecto `http://localhost:8094/predict`, módulo `motor-vision`) con tiempo máximo de 3 s y 1 reintento; la respuesta llega sin cambios. Modelo guía `divlara-e14-mlp` con ONNX Runtime dentro del motor. Acepta dos formatos excluyentes: (1) **P-1 landmarks** `{ frames: [{ indiceFrame?, timestampMs?, landmarks: [{ id, x, y, z, visibility?, worldX?, worldY?, worldZ? }] }], fps? }` (nominalmente 20 frames @ 10 FPS, también acepta snake_case `frame_index`/`landmark_id`/`world_x`; si falta iris/cara en pose33 imputa con `scaler.mean`) y (2) **v1 compatibilidad** `{ features: [343 floats] }` (orden `feature_columns` de `models/divlara-e14-mlp/meta.json`; longitud distinta → `400 cantidad_features_invalida`). Aplica normalización `(x - mean) / scale` con `scaler.json` e infiere en memoria RAM sin inferir emociones (RNF10 / P-1); los landmarks y el video nunca se guardan. Si se envía `sesionId` (la entrevista propia) y opcionalmente `timestampMs` (ms desde el inicio de la simulación; si falta se usa la hora del servidor), las predicciones 0-8 de ese instante se guardan para el reporte (`GET /api/v1/vision/reporte/{sesion}`); reenviar el mismo instante no duplica. **Permiso de cámara (D38):** si la versión del consentimiento de la persona ofrece `analisis_conducta_camara` y no lo aceptó, responde `403 permiso_camara_requerido` sin procesar nada. `404 entrevista_no_encontrada` si la sesión no es del usuario, `400 timestamp_invalido`. Responde `{ versionModelo, predicciones, escala: '0-8', mensaje }` (en modo P-1 con `frames` agrega además los campos opcionales `mano_cara_una`, `mano_cara_dos` en `[0.0, 1.0]` y `mano_cara_conteo` en `0|1|2` para desagregar contacto de una mano vs ambas sin modificar `predicciones`). Si el motor responde pero le faltan artefactos (`modelo.onnx`, `scaler.json`, `meta.json`) → `503 modelo_no_disponible`; si el motor no responde, está caído o contesta algo inutilizable → `503 MOTOR_NO_DISPONIBLE` (la app muestra «sin conexión»)."),
        req("Reporte de la simulación (texto tabulado)", "GET", "/api/v1/vision/reporte/{{sesionId}}",
            espera=[200, 404], omitir_en_prueba=True,
            desc="Responde `text/plain` (no JSON): cabecera (sesión, duración, predicciones), **línea de tiempo** de tramos continuos de una misma acción `hh:mm:ss  hh:mm:ss  ACCION  DUR` y **resumen por acción** (veces, total, máximo y promedio por tramo; orden por tiempo total descendente), con columnas de ancho fijo. Una acción es la variable del modelo con mayor valor en ese instante si llega a 4.0 de 8; antes de la primera predicción se muestra `(esperando ventana)` y sin ninguna sobre el umbral `(sin accion reconocida)`. Sin datos: `sin predicciones registradas para esta sesion`. Solo el dueño de la sesión (`404 entrevista_no_encontrada` si no). Las predicciones se guardan con `POST /api/v1/vision/predecir` + `sesionId` y se borran con `POST /api/v1/entrevistas/{id}/borrar`."),
        req("Detalle de la entrevista", "GET", "/api/v1/entrevistas/{{sesionId}}", desc="La corrección se muestra recién al terminar."),
        req("Finalizar entrevista", "POST", "/api/v1/entrevistas/{{sesionId}}/finalizar",
            desc="Requiere al menos una respuesta. Lanza en segundo plano el reporte de feedback."),
        req("Historial de entrevistas", "GET", "/api/v1/entrevistas", consulta=[("pagina", "1"), ("tamano", "20")]),
        req("Cancelar entrevista", "POST", "/api/v1/entrevistas/{{sesionId}}/cancelar", espera=[200, 409], omitir_en_prueba=True,
            desc="Solo una entrevista en curso (`409 entrevista_no_activa` si ya terminó)."),
    ]),
    ("11 · Feedback", "Reporte de la entrevista (se genera en segundo plano al finalizarla) y progreso por skill.\n\n- **Puntaje global**: técnico 50 %, blando 30 %, lenguaje corporal 20 % (promedio de las métricas de video); si algo no se midió, su peso se reparte. Las preguntas sin responder cuentan 0.\n- **Respuestas abiertas**: motor freemium (sin costo) para todos; IA para usuarios premium (hasta `LIMITE_EVALUACIONES_IA_MENSUAL` reportes por mes, 30 por defecto) si hay `OPENAI_API_KEY` o `ANTHROPIC_API_KEY`. Si se alcanza el tope o la IA falla se usa el freemium (`modoEvaluacion = freemium`): el reporte siempre sale.\n- Si la generación falla, el usuario ve un mensaje claro y `puedeReintentar`; el código del error queda solo en la BD.", [
        req("Reporte de la entrevista", "GET", "/api/v1/entrevistas/{{sesionId}}/reporte",
            desc="`estado`: generando | listo | error. Si es `generando`, volver a consultar en unos segundos. `puedeReintentar` indica si sirve reintentar. Un reporte que se cortó por un reinicio del servidor pasa a `error` reintentable (al instante si el apagado fue ordenado; si no, en unos 15 min como máximo)."),
        req("Reintentar reporte", "POST", "/api/v1/entrevistas/{{sesionId}}/reporte/reintentar", espera=[202, 409],
            desc="Solo si terminó con error (hasta 3 intentos). `409 reporte_no_reintentable`."),
        req("Mis reportes", "GET", "/api/v1/reportes"),
        req("Mi progreso por skill", "GET", "/api/v1/me/progreso"),
    ]),
    ("12 · Práctica", "Rondas de preguntas escritas (sin video) con feedback inmediato.\n\n- Alternativas: se corrigen contra la opción correcta y devuelven su explicación. Abiertas: motor freemium; cuentan como correctas desde 60 puntos.\n- Una práctica en curso a la vez: empezar otra abandona la anterior.\n- Suma puntaje a cada skill en el progreso, pero no cambia su nivel (eso lo decide la nivelación).", [
        req("Iniciar práctica", "POST", "/api/v1/practicas", body={"cargoId": "{{cargoId}}", "modo": "mixto", "nivel": "junior", "cantidadPreguntas": 3},
            espera=[201], guarda={
                "practicaId": ("j.sesionId", lambda j: j.get("sesionId")),
                "preguntaPracticaId": ("j.preguntas[0].preguntaId", lambda j: primero_de_alternativas(j.get("preguntas"), "preguntaId", "opciones", "opcionId")[0]),
                "opcionPracticaId": ("(j.preguntas[0].opciones && j.preguntas[0].opciones.length) ? j.preguntas[0].opciones[0].opcionId : ''",
                                     lambda j: primero_de_alternativas(j.get("preguntas"), "preguntaId", "opciones", "opcionId")[1])},
            desc="Con `skillId` practica esa skill; si no, el cargo. `modo`: opcion_multiple | abierta_texto | mixto. Empezar otra abandona la anterior."),
        req("Responder (feedback inmediato)", "POST", "/api/v1/practicas/{{practicaId}}/respuestas",
            body={"preguntaId": "{{preguntaPracticaId}}", "opcionId": "{{opcionPracticaId}}", "texto": "Una corrutina se suspende sin bloquear el hilo.", "tiempoRespuestaMs": 4000},
            desc="Devuelve si es correcta, el puntaje (0-100), la opción correcta, la respuesta ideal y el feedback."),
        req("Detalle de la práctica", "GET", "/api/v1/practicas/{{practicaId}}"),
        req("Finalizar práctica", "POST", "/api/v1/practicas/{{practicaId}}/finalizar", desc="Promedio de lo respondido; suma puntaje a cada skill."),
        req("Mis prácticas", "GET", "/api/v1/practicas"),
        req("Historial de todas las pruebas", "GET", "/api/v1/pruebas/historial"),
        req("Sincronizar intentos offline", "POST", "/api/v1/sync/attempts",
            body={"attempts": [{"localAttemptId": "local-{{$timestamp}}", "skillId": "{{skillId}}", "modo": "abierta_texto", "categoria": "tecnica",
                                "nivelPreguntas": "junior", "fechaCreacionIso": "2026-01-15T10:00:00Z",
                                "respuestas": [{"preguntaId": "pregunta-offline-1", "enunciado": "¿Qué es Kotlin?", "respuestaTexto": "Un lenguaje", "esCorrecta": True, "puntaje": 8, "orden": 1}]}]},
            espera=[200, 400], desc="Idempotente por `localAttemptId`. Requiere un `skillId` existente (si no hay skills, `400 skill_no_encontrada`)."),
        req("Preguntas abiertas para revisar sin conexión", "GET", "/api/v1/revision-local/preguntas?cantidad=20",
            desc="T3.13, **sin IA**. Preguntas `abierta_texto` aprobadas, al azar, **con** `respuestaIdeal` y `rubrica` (a diferencia de `GET /api/v1/preguntas`, que no las manda): la app las guarda y revisa el texto en el teléfono sin internet. Filtros `nivel`, `categoria`, `cantidad` (1-50, por defecto 20; `400 cantidad_invalida`). Responde `{ versionRevisor, preguntas: [{ id, tipo, categoria, nivel, enunciado, respuestaIdeal, rubrica }] }`; `versionRevisor` cambia si cambia la fórmula."),
        req("Subir respuestas revisadas sin conexión", "POST", "/api/v1/revision-local/respuestas",
            body={"respuestas": [{"idLocal": "local-{{$timestamp}}", "preguntaId": "{{preguntaId}}", "texto": "Uso cache-aside con Redis y un TTL.", "scoreLocal": 50.0, "bandaLocal": "CERCANA", "revisadoEnMs": 1700000000000}]},
            espera=[200, 400],
            desc="T3.13, **sin IA**. Solo texto (nunca audio ni video). El servidor repite la revisión léxica con la **misma fórmula** de la app (puntaje 0-100 y banda APROBADA ≥ 70 / CERCANA ≥ 40 / REVISAR) y guarda la suya: `scoreServidor` es el que vale; `coincide` avisa si el puntaje del teléfono (`scoreLocal`/`bandaLocal`, opcionales) es el mismo. Idempotente por `idLocal` y usuario: un reenvío responde `estado: ya_recibida` sin duplicar. Por respuesta `estado` es `guardada`, `ya_recibida` o `rechazada` (la pregunta ya no está disponible: la app no debe reintentar). Hasta 100 por lote; `400` con `lote_vacio`, `lote_demasiado_grande`, `id_local_invalido`, `id_local_repetido`, `pregunta_invalida`, `texto_vacio`, `texto_demasiado_largo` (4000) o `puntaje_invalido`; un lote con algo malformado no guarda nada."),
        req("Guardar una llamada en vivo", "POST", "/api/v1/llamadas",
            body={"idLocal": "llamada-{{$timestamp}}", "fechaInicioMs": 1700000000000, "duracionSeg": 120, "preguntasCnt": 3,
                  "resumen": {"acciones": [{"accion": "head_nodding", "veces": 2, "totalMs": 9000, "maximoMs": 6000}],
                              "linea": [{"inicioMs": 0, "finMs": 3000, "accion": "sin_accion"}, {"inicioMs": 3000, "finMs": 9000, "accion": "head_nodding"}]}},
            espera=[200, 201], guarda={"llamadaId": ("j.id", lambda j: j.get("id"))},
            desc="T3.15. Registra una llamada en vivo terminada (la app la guarda en el teléfono y la sube cuando hay red). Idempotente por `idLocal` y usuario: `201` la guarda, `200` si ya estaba. `resumen` es el reporte tabulado de T3.10 (`acciones`: veces/totalMs/maximoMs por acción; `linea`: tramos); si falta y viene `sesionId`, el servidor lo deriva de las predicciones de esa sesión. `resumen.segmentos` (opcional: `idTarget`, `inicioMs`, `finMs`, `valorMax` por evento) solo se usa para calcular el `feedback` y no se guarda. Solo números derivados, nunca landmarks ni video. `400` con `id_local_invalido`, `fecha_invalida`, `duracion_invalida`, `preguntas_invalidas`, `resumen_invalido`, `resumen_demasiado_grande` o `id_invalido`. **Permiso de cámara (D38):** sin él la llamada se guarda solo con la duración y las preguntas (sin acciones, línea ni feedback), y retirarlo vacía el resumen de las llamadas ya guardadas."),
        req("Historial de llamadas", "GET", "/api/v1/llamadas?pagina=1&tamano=20",
            desc="T3.15. Llamadas del usuario, la más reciente primero. Responde `{ elementos: [{ id, idLocal, fechaInicioMs, duracionSeg, preguntasCnt, accionesCnt }], total, pagina, tamano }`."),
        req("Detalle de una llamada", "GET", "/api/v1/llamadas/{{llamadaId}}",
            desc="T3.15. Agrega `sesionId`, `acciones` (ocurrencias, tiempo total y máximo por pose) y `linea` (línea de tiempo) y, en las guardadas desde el feedback N1, `feedback: { ejes: [{ id, score, segundos, pctLlamada, veredicto }], resumen, peorEje }` (campo agregado: ausente en llamadas antiguas). Ejes `manos_cara`, `mirada`, `presencia_cuerpo`, `apoyo_mesa`; `score = clamp(0..10, 10 − k × tasa)` con `tasa = segundos / duración`; bajo 10 s de llamada `score` y `pctLlamada` no viajan (solo los segundos). `peorEje` (el de menor score bajo 8; ante empate, en ese orden) da 1-2 frases en `resumen`; si no hay ninguno, un mensaje positivo y `peorEje` ausente. Sin IA. `404 llamada_no_encontrada` si no existe o es de otro usuario."),
        req("Evaluar texto (freemium)", "POST", "/api/v1/practice/evaluate-freemium",
            body={"userText": "Un deadlock bloquea procesos", "idealText": "Un deadlock bloquea procesos que esperan recursos", "expectedKeywords": ["deadlock", "recursos"]}),
    ]),
    ("13 · Nivelación", "Test para saber el nivel actual y las brechas contra el cargo.\n\n- **Nivel**: se sube de junior a senior mientras el promedio del nivel llegue a 60; un nivel sin preguntas corta la subida.\n- **Brecha**: por cada skill evaluada contra el nivel que pide el cargo; prioridad alta si faltan 2 niveles o la skill es obligatoria.\n- **Mínimo con evidencia** (D42): si ningún nivel de una skill llega a 60, la brecha suma un nivel (un cargo junior queda con brecha 1). `nivelActual` sigue en junior porque es el mínimo: si `brecha` es mayor que la distancia entre `nivelRequerido` y `nivelActual`, todavía no alcanza junior.\n- No cambia el nivel del perfil: se informa como nivel sugerido.", [
        req("Iniciar nivelación", "POST", "/api/v1/nivelacion", body={"cargoId": "{{cargoId}}"}, espera=[201], guarda={
                "intentoId": ("j.intentoId", lambda j: j.get("intentoId")),
                "preguntaNivelacionId": ("j.preguntas[0].preguntaId", lambda j: primero_de_alternativas(j.get("preguntas"), "preguntaId", "opciones", "opcionId")[0]),
                "opcionNivelacionId": ("(j.preguntas[0].opciones && j.preguntas[0].opciones.length) ? j.preguntas[0].opciones[0].opcionId : ''",
                                       lambda j: primero_de_alternativas(j.get("preguntas"), "preguntaId", "opciones", "opcionId")[1])},
            desc="Usa el test del admin para el cargo o 3 técnicas por nivel desde el banco. `409 preguntas_insuficientes`."),
        req("Detalle de la nivelación", "GET", "/api/v1/nivelacion/{{intentoId}}"),
        req("Rendir nivelación", "POST", "/api/v1/nivelacion/{{intentoId}}/respuestas",
            body={"respuestas": [{"preguntaId": "{{preguntaNivelacionId}}", "opcionId": "{{opcionNivelacionId}}", "texto": "Una corrutina se suspende sin bloquear el hilo."}]},
            desc="Se rinde una sola vez. Las no respondidas cuentan 0. Devuelve nivel global, brechas y skills que cumple."),
        req("Último resultado", "GET", "/api/v1/nivelacion/resultado", espera=[200, 204]),
        req("Mis niveles por skill", "GET", "/api/v1/me/niveles-skill"),
    ]),
    ("14 · Tests de nivelación (admin)", "", [
        req("Crear test de nivelación", "POST", "/api/v1/admin/tests-nivelacion", ADMIN,
            body={"titulo": "Nivelación Postman {{$timestamp}}", "cargoId": "{{cargoId}}", "area": "backend", "preguntasIds": ["{{preguntaId}}", "{{preguntaId}}", "{{preguntaId}}"]},
            espera=[201, 400], omitir_en_prueba=True, guarda={"testNivelacionId": ("j.testId", lambda j: j.get("testId"))},
            desc="3 a 30 preguntas aprobadas, distintas y sin video (reemplaza los ids de ejemplo). `nivelObjetivo` por defecto `mixto`."),
        req("Listar tests", "GET", "/api/v1/admin/tests-nivelacion", ADMIN, consulta=[("activo", "true")]),
        req("Ver test", "GET", "/api/v1/admin/tests-nivelacion/{{testNivelacionId}}", ADMIN, omitir_en_prueba=True),
        req("Editar test", "PUT", "/api/v1/admin/tests-nivelacion/{{testNivelacionId}}", ADMIN,
            body={"titulo": "Nivelación Postman (editada)", "cargoId": "{{cargoId}}", "area": "backend", "nivelObjetivo": "mixto",
                  "preguntasIds": ["<id de pregunta 1>", "<id de pregunta 2>", "<id de pregunta 3>"]}, omitir_en_prueba=True),
        req("Desactivar test", "DELETE", "/api/v1/admin/tests-nivelacion/{{testNivelacionId}}", ADMIN, omitir_en_prueba=True,
            desc="Baja lógica. `GET` y `PUT /api/v1/admin/tests-nivelacion/{id}` para ver y editar."),
    ]),
    ("15 · App Android (/api/prueba-practica)", "Contrato que ya usa la app: crea y rinde cada prueba de una vez.", [
        req("Crear práctica (PR)", "POST", "/api/prueba-practica/front",
            body={"sector": "backend", "nivel": "jr", "metaCargo": "{{nombreCargo}}", "tipoPrueba": "PR"}, espera=[201, 409], guarda={
                "pruebaId": ("j.pruebaId", lambda j: j.get("pruebaId")),
                "preguntaAppId": ("j.preguntas[0].preguntaId", lambda j: (j.get("preguntas") or [{}])[0].get("preguntaId", "")),
                "opcionAppId": ("(j.preguntas[0].configRespuesta.opciones || [{id: ''}])[0].id",
                                lambda j: ((j.get("preguntas") or [{}])[0].get("configRespuesta", {}).get("opciones") or [{"id": ""}])[0]["id"])},
            desc="`tipoPrueba`: ENT entrevista · PR práctica técnica · BL práctica blanda · NV nivelación. Busca el cargo por `metaCargo`. "
            "Con `ENT` la entrevista en curso se reemplaza (se cancela en la misma transacción que crea la nueva) y con `PR`/`BL` "
            "la práctica en curso queda abandonada, pero solo si la nueva se crea: con `409 preguntas_insuficientes` la anterior sigue en curso."),
        req("Enviar respuestas", "POST", "/api/prueba-practica/{{pruebaId}}/respuestas",
            body={"pruebaId": "{{pruebaId}}", "respuestas": [{"preguntaId": "{{preguntaAppId}}", "opcionesSeleccionadas": ["{{opcionAppId}}"], "respuestaTexto": "Mi respuesta"}]},
            espera=[200, 400, 404],
            desc="Acepta `respuestaTexto` (práctica, nivelación) y `respuestaAbierta` (entrevista). Las que vienen en blanco se omiten."),
        req("Historial de intentos", "GET", "/api/prueba-practica/intentos"),
    ]),
    ("16 · Administración de usuarios", "Solo admin.", [
        req("Listar usuarios", "GET", "/admin/usuarios", ADMIN),
        req("Crear usuario", "POST", "/admin/usuarios", ADMIN,
            body={"correo": "creado.{{$timestamp}}@ejemplo.com", "contrasena": "Clave-segura-1", "nombre": "Creado por admin", "rol": "user"}, espera=[201],
            desc="Alias antiguo: `POST /admin/users`."),
        req("Cambiar rol", "PATCH", "/admin/usuarios/{{usuarioId}}/rol", ADMIN, body={"nuevoRol": "user"}, omitir_en_prueba=True,
            desc="`user` | `admin`. Un admin no puede quitarse el rol a sí mismo."),
        req("Restablecer contraseña", "PATCH", "/admin/usuarios/{{usuarioId}}/password", ADMIN, body={"nuevaContrasena": "Clave-segura-1"}, omitir_en_prueba=True),
        req("Desactivar usuario", "DELETE", "/admin/usuarios/{{usuarioId}}", ADMIN, omitir_en_prueba=True,
            desc="⚠️ No borra: desactiva y cierra sus sesiones. `PATCH /admin/usuarios/{id}/activar` lo reactiva."),
        req("Reactivar usuario", "PATCH", "/admin/usuarios/{{usuarioId}}/activar", ADMIN, omitir_en_prueba=True),
        req("Costos de IA", "GET", "/api/v1/admin/costos-ia", ADMIN, consulta=[("desde", "2026-11-01"), ("hasta", "2026-11-30")],
            desc="Gasto en IA por día (UTC) y por modelo: `reportes` (entrevistas evaluadas con IA, premium) y `generacionPreguntas`. "
                 "Sin fechas: los últimos 30 días; máximo 92 (`400 rango_invalido`); fecha mal escrita: `400 parametro_invalido`. "
                 "`fallidas` son llamadas que respondieron mal: se pagaron igual y su costo va en `costoEstimadoUsd` (tabla de precios del sistema). "
                 "Costos en USD con 6 decimales. `topeGeneracionPreguntas` es el gasto del mes UTC en curso (no depende del rango) frente al "
                 "tope de generación con IA: `mes`, `gastadoUsd`, `topeUsd`, `restanteUsd`, `fechaReposicion` (`null` si está desactivado), "
                 "`estaDesactivado` y `estaAgotado`; la próxima generación responde `429 tope_generacion_ia_alcanzado` si uno de los dos "
                 "es `true` (D28)."),
    ]),
    ("17 · Cierre de sesión", "", [
        req("Cerrar sesión", "POST", "/auth/logout", PUBLICA, body={"refreshToken": "{{refreshToken}}"}, desc="Revoca el refresh token."),
    ]),
    ("18 · Rutas antiguas (alias)", "Rutas que siguen funcionando por compatibilidad con el panel y la app anteriores. "
     "Para código nuevo, usar las de las carpetas anteriores.", [
        req("Cargos (alias)", "GET", "/market/cargos", PUBLICA, desc="Igual que `GET /api/v1/cargos`."),
        req("Requisitos del cargo (formato antiguo)", "GET", "/market/cargos/{{cargoId}}/skills", PUBLICA,
            desc="Solo la lista de requisitos (la matriz completa está en `GET /api/v1/cargos/{id}/skills`)."),
        req("Crear usuario (alias)", "POST", "/admin/users", ADMIN,
            body={"correo": "alias.{{$timestamp}}@ejemplo.com", "contrasena": "Clave-segura-1", "rol": "user"}, espera=[201],
            desc="Igual que `POST /admin/usuarios`."),
        req("Publicar texto de consentimiento (alias)", "POST", "/admin/consent/text", ADMIN,
            body={"version": "2.0.0", "title": "EULA", "body": "Texto", "alcances": ["estadisticas_uso", "marketing", "analisis_conducta_camara"]}, omitir_en_prueba=True, espera=[201, 409],
            desc="⚠️ Igual que `POST /api/v1/legal/admin/eula`: cambia el texto vigente para todos (mismo 409)."),
        req("Generar preguntas con IA (alias)", "POST", "/api/v1/admin/questions/generate-ai", ADMIN,
            body={"cargo_id": "{{cargoId}}", "nivel": "junior", "cantidad": 2}, omitir_en_prueba=True,
            desc="⚠️ Igual que `POST /api/v1/admin/preguntas/generar-ia` (llama al LLM), con los mismos dos 429: "
            "`tope_generacion_ia_alcanzado` (gasto del mes en el tope) y `demasiadas_solicitudes` (comparte el contador por IP con la ruta nueva)."),
        req("Callback de Google (web)", "GET", "/auth/google/callback", PUBLICA, omitir_en_prueba=True,
            desc="Lo llama Google al terminar el login web; no se usa desde Postman."),
    ]),
]


# ─── Colección Postman v2.1 ──────────────────────────────────────────────────

# Toda respuesta 2xx de estos métodos trae `mensaje` (salvo 204, que no tiene cuerpo).
METODOS_ESCRITURA = {"POST", "PUT", "PATCH", "DELETE"}

def item_postman(r):
    ruta = r["ruta"].lstrip("/")
    url = {"raw": "{{baseUrl}}/" + ruta, "host": ["{{baseUrl}}"], "path": ruta.split("/")}
    if r["consulta"]:
        url["query"] = [{"key": k, "value": v} for k, v in r["consulta"]]
        url["raw"] += "?" + "&".join(f"{k}={v}" for k, v in r["consulta"])
    peticion = {"method": r["metodo"], "header": [], "url": url, "description": r["desc"]}
    if r["auth"] == PUBLICA:
        peticion["auth"] = {"type": "noauth"}
    elif r["auth"] == ADMIN:
        peticion["auth"] = {"type": "bearer", "bearer": [{"key": "token", "value": "{{adminToken}}", "type": "string"}]}
    if r["body"] is not None:
        peticion["header"].append({"key": "Content-Type", "value": "application/json"})
        peticion["body"] = {"mode": "raw", "raw": json.dumps(r["body"], ensure_ascii=False, indent=2), "options": {"raw": {"language": "json"}}}
    item = {"name": r["nombre"], "request": peticion}
    lineas = []
    if r["guarda"]:
        lineas = ["if (pm.response.code >= 200 && pm.response.code < 300 && pm.response.text()) {", "    const j = pm.response.json();"]
        lineas += [f"    pm.collectionVariables.set(\"{var}\", {js});" for var, (js, _) in r["guarda"].items()]
        lineas.append("}")
    if r["metodo"] in METODOS_ESCRITURA:
        lineas += [
            "if (pm.response.code >= 200 && pm.response.code < 300 && pm.response.code !== 204) {",
            "    pm.test(\"Responde un mensaje de éxito\", () => pm.expect(pm.response.json().mensaje).to.be.a(\"string\").and.not.empty);",
            "}",
        ]
    if lineas:
        item["event"] = [{"listen": "test", "script": {"type": "text/javascript", "exec": lineas}}]
    return item


def coleccion():
    return {
        "info": {
            "_postman_id": str(uuid.uuid5(uuid.NAMESPACE_URL, "entrevistaapp-api")),
            "name": NOMBRE,
            "description": "API del backend de EntrevistaAPP. Documentación completa: docs/documentacion/API.md (generada junto con esta colección).\n\n"
                           "1. Importar también el entorno `EntrevistaAPP_local.postman_environment.json` (o cambiar `baseUrl`).\n"
                           "2. Ejecutar **Registrar usuario** o **Login**: los tokens se guardan solos.\n"
                           "3. Para lo de admin, **Login admin** con una cuenta de rol admin.\n"
                           "Las carpetas están en el orden del flujo: cada request guarda los ids que usa la siguiente.\n"
                           "⚠️ = cuesta dinero, consume cuota de APIs externas, manda correos o borra datos.",
            "schema": "https://schema.getpostman.com/json/collection/v2.1.0/collection.json",
        },
        "auth": {"type": "bearer", "bearer": [{"key": "token", "value": "{{accessToken}}", "type": "string"}]},
        "variable": [{"key": k, "value": v} for k, v in VARIABLES.items()],
        "item": [{"name": nombre, "description": desc, "item": [item_postman(r) for r in reqs]} for nombre, desc, reqs in CARPETAS],
    }


def entorno():
    return {
        "id": str(uuid.uuid5(uuid.NAMESPACE_URL, "entrevistaapp-local")),
        "name": "EntrevistaAPP local",
        "values": [{"key": k, "value": VARIABLES[k], "enabled": True, "type": "secret" if "contrasena" in k.lower() else "default"}
                   for k in ("baseUrl", "correo", "contrasena", "correoAdmin", "contrasenaAdmin")],
        "_postman_variable_scope": "environment",
    }

# ─── API.md ──────────────────────────────────────────────────────────────────

INTRODUCCION = """# API de EntrevistaAPP

> Archivo generado por `docs/documentacion/GENERAR_DOCUMENTACION.py`. No editar a mano: cambiar la definición y volver a generar.

Backend Kotlin + Ktor. Todas las respuestas son JSON en UTF-8. La colección de Postman con los mismos endpoints está en
[`postman/`](postman/) (ver [README](README.md)).

## Conceptos generales

### URL base
| Entorno | URL |
|---|---|
| Local | `http://localhost:8080` |

### Autenticación
- **JWT Bearer**: `Authorization: Bearer <accessToken>`. El `accessToken` dura **15 minutos**.
- `POST /auth/login` y `POST /auth/register` entregan `accessToken` y `refreshToken` (dura **15 días**).
- `POST /auth/refresh` rota el refresh token: el anterior deja de servir. Reusar uno ya rotado revoca todas las sesiones.
- **Roles**: `user` y `admin`. Las rutas de admin responden `401` sin token y `403` con un token de usuario normal.
- En las tablas: **Pública** (sin token), **Usuario** (cualquier sesión), **Admin** (rol admin).

### Formato de error
Todos los errores usan el mismo cuerpo, con un código estable para el cliente y un mensaje en español para mostrar:
```json
{ "error": "entrevista_en_progreso", "mensaje": "Ya tienes una entrevista en curso…", "message": "Ya tienes una entrevista en curso…" }
```
`message` repite `mensaje` por compatibilidad con la app Android. Excepción: `POST /auth/register` responde
`{"error": "email_in_use"}` (409) y `{"error": "invalid_country" | "invalid_birthdate"}` (422), como lo espera la app.

| HTTP | Cuándo |
|---|---|
| 400 | Datos inválidos o regla de negocio no cumplida (`id_invalido`, `nivel_invalido`, `sin_respuestas`…) |
| 401 | Sin sesión, token vencido o credenciales incorrectas |
| 403 | Sesión válida sin permiso (rutas de admin) |
| 404 | No existe, o es de otro usuario (no se revela que existe) |
| 409 | Choca con el estado actual (`entrevista_en_progreso`, `pregunta_ya_respondida`, `compra_ya_registrada`…) |
| 429 | Límite superado: `demasiadas_solicitudes` (por IP), `demasiados_intentos` (login) o `tope_generacion_ia_alcanzado` (gasto mensual en generar preguntas con IA) |
| 500 | Error inesperado (`error_interno`); el detalle queda en el log, nunca en la respuesta |
| 502 | Un proveedor externo respondió algo inutilizable (ej: el LLM) |
| 503 | Un proveedor externo o la base de datos no está disponible |

### Respuestas de éxito
Toda respuesta exitosa de un `POST`, `PUT`, `PATCH` o `DELETE` trae `mensaje`: un texto en español para mostrarle al
usuario. Si la operación devuelve un recurso, `mensaje` va como un campo más junto a los datos (no los envuelve):
```json
{ "id": "…", "estado": "aprobada", "enunciado": "…", "mensaje": "Pregunta creada y aprobada" }
```
Si no hay recurso que devolver, la respuesta es `{ "ok": true, "mensaje": "Perfil actualizado" }`. Las que Android ya
leía como `message` (contraseñas, borrar cuenta, admin de usuarios) traen los dos campos con el mismo texto.
Los `GET` devuelven solo los datos; `204` significa "no hay nada" (ej: no hay entrevista en curso) y no trae cuerpo.

### Convenciones
- **Fechas**: ISO-8601 en UTC (`2026-10-03T14:05:00Z`); fechas sin hora `YYYY-MM-DD`.
- **Ids**: UUID. Un id mal formado en la ruta responde `400 id_invalido`.
- **Niveles**: `junior | semisenior | senior` (también se aceptan `jr | mid | sr`).
- **Paginación**: `?pagina=1&tamano=20` donde aplica (tamaño máximo 100).
- **Límites por IP**: registro 30 cada 10 min; recuperación de contraseña 5 cada 15 min; generación de preguntas con
  IA (admin) 30 cada 60 min. **Login**: 5 contraseñas incorrectas bloquean el correo 15 min.
- ⚠️ en una descripción = cuesta dinero (LLM), consume cuota de APIs externas, manda correos o borra datos.
"""

ETIQUETA_AUTH = {PUBLICA: "Pública", USUARIO: "Usuario", ADMIN: "Admin"}


def ancla(texto):
    texto = texto.lower()
    texto = re.sub(r"[^\w\s-]", "", texto, flags=re.UNICODE)
    # Igual que GitHub: cada espacio pasa a guion (no se colapsan).
    return texto.strip().replace(" ", "-")


def catalogo_errores():
    """Códigos de error que lanza el backend, leídos del código fuente (nunca quedan desactualizados)."""
    estado = {"ErrorValidacion": 400, "ErrorNoAutorizado": 401, "ErrorProhibido": 403, "ErrorNoEncontrado": 404,
              "ErrorConflicto": 409, "ErrorDemasiadosIntentos": 429, "ErrorRespuestaExterna": 502, "ErrorServicioExterno": 503}
    patron = re.compile(r'(' + "|".join(estado) + r')\(\s*"([a-z0-9_]+)"(?:\s*,\s*"((?:[^"\\]|\\.)*)")?')
    codigos = {}
    for raiz, _, archivos in os.walk(CODIGO_FUENTE):
        for nombre in archivos:
            if not nombre.endswith(".kt"):
                continue
            texto = open(os.path.join(raiz, nombre), encoding="utf-8").read()
            for clase, codigo, mensaje in patron.findall(texto):
                actual = codigos.get((estado[clase], codigo))
                if actual is None or (not actual and mensaje):
                    codigos[(estado[clase], codigo)] = mensaje
    filas = ["| HTTP | Código | Mensaje |", "|---|---|---|"]
    for (http, codigo), mensaje in sorted(codigos.items()):
        mensaje = re.sub(r"\$\{[^}]*\}|\$[A-Za-z_]+", "…", mensaje).replace("|", "\\|")
        filas.append(f"| {http} | `{codigo}` | {mensaje} |")
    return "\n".join(filas), len(codigos)


def api_md():
    partes = [INTRODUCCION, "## Índice\n"]
    partes += [f"- [{nombre}](#{ancla(nombre)})" for nombre, _, _ in CARPETAS]
    partes.append("- [Catálogo de códigos de error](#catálogo-de-códigos-de-error)\n")
    for nombre, desc, reqs in CARPETAS:
        partes.append(f"## {nombre}\n")
        if desc:
            partes.append(desc + "\n")
        partes += ["| Método | Ruta | Auth | Qué hace |", "|---|---|---|---|"]
        for r in reqs:
            partes.append(f"| `{r['metodo']}` | `{r['ruta']}` | {ETIQUETA_AUTH[r['auth']]} | {r['nombre']} |")
        partes.append("")
        for r in reqs:
            partes.append(f"### {r['nombre']}\n")
            ruta = r["ruta"] + ("?" + "&".join(f"{k}={v}" for k, v in r["consulta"]) if r["consulta"] else "")
            partes.append(f"`{r['metodo']} {ruta}` · {ETIQUETA_AUTH[r['auth']]} · responde " + ", ".join(f"`{e}`" for e in r["espera"]) + "\n")
            if r["desc"]:
                partes.append(r["desc"] + "\n")
            if r["body"] is not None:
                partes.append("```json\n" + json.dumps(r["body"], ensure_ascii=False, indent=2) + "\n```\n")
    tabla, cantidad = catalogo_errores()
    partes += ["## Catálogo de códigos de error\n",
               f"Los {cantidad} códigos que puede devolver el backend en `error`, leídos del código fuente.\n", tabla, ""]
    return "\n".join(partes)


# ─── --probar: recorre la colección contra un servidor ───────────────────────

def probar(url_base, correo, contrasena, correo_admin, contrasena_admin):
    variables = dict(VARIABLES, baseUrl=url_base, correo=correo, contrasena=contrasena, correoAdmin=correo_admin, contrasenaAdmin=contrasena_admin)

    def sustituir(texto):
        texto = texto.replace("{{$timestamp}}", str(int(time.time() * 1000)))
        for k, v in variables.items():
            texto = texto.replace("{{" + k + "}}", str(v or ""))
        return texto

    fallas, ejecutadas = [], 0
    for carpeta, _, reqs in CARPETAS:
        for r in reqs:
            if r["omitir"]:
                continue
            ruta = sustituir(r["ruta"]) + ("?" + "&".join(f"{k}={sustituir(v)}" for k, v in r["consulta"]) if r["consulta"] else "")
            datos = sustituir(json.dumps(r["body"], ensure_ascii=False)).encode() if r["body"] is not None else None
            cabeceras = {"Content-Type": "application/json"} if datos else {}
            token = {USUARIO: variables["accessToken"], ADMIN: variables["adminToken"]}.get(r["auth"])
            if token:
                cabeceras["Authorization"] = "Bearer " + token
            peticion = urllib.request.Request(url_base + ruta, data=datos, headers=cabeceras, method=r["metodo"])
            try:
                with urllib.request.urlopen(peticion, timeout=30) as respuesta:
                    estado, texto = respuesta.status, respuesta.read().decode()
            except urllib.error.HTTPError as e:
                estado, texto = e.code, e.read().decode()
            ejecutadas += 1
            ok = estado in r["espera"]
            if ok and r["metodo"] in METODOS_ESCRITURA and 200 <= estado < 300 and estado != 204:
                ok = bool(texto) and bool(json.loads(texto).get("mensaje"))
                if not ok:
                    texto = "sin mensaje de éxito: " + texto
            print(f"  [{'OK' if ok else 'FALLA'}] {estado} {r['metodo']:6} {r['ruta']:55} {carpeta} · {r['nombre']}")
            if not ok:
                fallas.append(f"{r['nombre']}: {estado} {texto[:200]}")
            if 200 <= estado < 300 and r["guarda"] and texto:
                j = json.loads(texto)
                for var, (_, extraer) in r["guarda"].items():
                    try:
                        variables[var] = extraer(j) or ""
                    except (KeyError, IndexError, TypeError):
                        variables[var] = ""
    print(f"\nResultado: {ejecutadas - len(fallas)} de {ejecutadas} requests respondieron lo esperado")
    for f in fallas:
        print("  -", f)
    return not fallas


if __name__ == "__main__":
    os.makedirs(CARPETA_POSTMAN, exist_ok=True)
    with open(os.path.join(CARPETA_POSTMAN, "EntrevistaAPP.postman_collection.json"), "w", encoding="utf-8", newline="\n") as f:
        json.dump(coleccion(), f, ensure_ascii=False, indent=2)
    with open(os.path.join(CARPETA_POSTMAN, "EntrevistaAPP_local.postman_environment.json"), "w", encoding="utf-8", newline="\n") as f:
        json.dump(entorno(), f, ensure_ascii=False, indent=2)
    with open(os.path.join(CARPETA, "API.md"), "w", encoding="utf-8", newline="\n") as f:
        f.write(api_md())
    total = sum(len(r) for _, _, r in CARPETAS)
    print(f"Generado: API.md y colección de Postman ({len(CARPETAS)} carpetas, {total} requests)")
    if "--probar" in sys.argv:
        argumentos = sys.argv[sys.argv.index("--probar") + 1:]
        sys.exit(0 if probar(*argumentos) else 1)
