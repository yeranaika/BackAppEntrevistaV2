---
tipo: arquitectura
tags: [errores, resiliencia, cache]
actualizado: 2026-11-07
---

# Manejo de errores y resiliencia

Sigue la skill del equipo `manejo-errores` (`.claude/skills/manejo-errores` en `proyectos_internos`).

## Errores de dominio → HTTP
Los servicios lanzan errores de `ERRORES/ERRORES_APLICACION.kt`; **nunca** códigos HTTP.
`CONFIGURACION_ERRORES.kt` (StatusPages) los traduce:

| Error | HTTP | Uso |
|---|---|---|
| `ErrorValidacion` | 400 | Entrada inválida o regla no cumplida |
| `ErrorNoAutorizado` | 401 | Sin sesión / credenciales |
| `ErrorProhibido` | 403 | Sin permiso |
| `ErrorNoEncontrado` | 404 | No existe **o es de otro usuario** |
| `ErrorConflicto` | 409 | Choca con el estado actual |
| `ErrorDemasiadosIntentos` | 429 | Bloqueo de login, intentos del código de recuperación y tope mensual de gasto en la generación de preguntas con IA (`tope_generacion_ia_alcanzado`, D23) |
| `ErrorRespuestaExterna` | 502 | Proveedor respondió algo inutilizable. Lleva los tokens que el proveedor informó (para auditar su costo; nunca viajan al cliente) |
| `ErrorServicioExterno` | 503 | Proveedor o BD no disponible |
| cualquier otra excepción | 500 `error_interno` | Se registra con traza; al cliente sin detalles |

Cuerpo: `{"error": "<codigo_snake_case>", "mensaje": "<texto en español>", "message": "<igual>"}`.
El código es **estable** (lo usa la app); el mensaje es para mostrar. Catálogo completo de códigos en [[API]].
El límite por IP (plugin `RateLimit`, D18) no pasa por `ErrorDemasiadosIntentos`: responde `429 demasiadas_solicitudes`
desde `CONFIGURACION_ERRORES.kt` (registro, recuperación y generación de preguntas con IA).

## Resiliencia de integraciones
`UTILIDADES/UTILIDAD_RESILIENCIA.kt` → `PoliticaResiliencia`: **timeout por intento**, **reintentos con espera
exponencial + aleatoriedad** solo ante fallas transitorias (IO, timeout, 429/5xx), **cortocircuito** tras N fallos, y
nunca reintenta una cancelación real. Cada integración tiene su política (LLM, correo, Google Play, cada API de empleo, Redis).

- **LLM**: solo reintenta errores HTTP del proveedor; una respuesta con formato inválido no se reintenta (cuesta tokens).
  En el reporte, si la IA falla se usa el motor freemium.
- **Redis**: *fail-open* — si cae, la app sigue sin caché ni contador compartido.
- **APIs de empleo**: cadena de respaldo hasta un dataset local de contingencia.
- **Google Play caído** → `503` (no se informa como "compra inválida").

## Base de datos
Pool **HikariCP** con timeout de conexión de 5 s. Toda escritura múltiple en una transacción (`transaccion { }`, en el
dispatcher de IO). `GET /health` hace `SELECT 1` (503 si falla).

## Procesos en segundo plano
Nunca lanzan hacia afuera: registran el error y dejan el estado persistido (ej. reporte en `error` con su código).
La única excepción es la **cancelación por apagado** (D20): no es un error, no se registra como tal y se relanza.
Antes, el reporte cortado queda en `error` con el código `generacion_interrumpida`: el intento no cuenta, el cupo de
IA se devuelve y la app muestra el botón de reintentar de siempre. Para distinguirla de un timeout interno se mira
si la corrutina sigue activa (`e is CancellationException && !isActive`). Si el proceso muere sin aviso (SIGKILL),
`TareaRescateReportes` deja esos reportes igual de reintentables al arrancar y cada 5 minutos.

Relacionado: [[Seguridad]] · [[Arquitectura general]] · [[Redis]]
