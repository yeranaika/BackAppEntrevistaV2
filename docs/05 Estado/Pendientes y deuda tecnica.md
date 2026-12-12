---
tipo: estado
tags: [pendientes, deuda-tecnica, backlog]
actualizado: 2026-11-17
---

# Pendientes y deuda técnica (backend)

Ordenados por prioridad sugerida. Al tomar uno, anotarlo aquí con la rama; al terminarlo, moverlo a [[Estado del proyecto]].

## Alta
- [x] **Mensajes de éxito claros** (2026-10-03, rama `refactor/mensajes-exito`): todo éxito de escritura trae
  `mensaje`; las 5 respuestas que llegaban `{}` ahora responden `{"ok": true, "mensaje": "…"}`.
- [x] **Probar la colección de Postman contra el servidor** (2026-10-03): 78 de 78 requests OK; se corrigió el `area` de los ejemplos.
- [x] **Límite por IP en Redis** (2026-11-06, rama `feature/limite-ip-redis`, D18 y D19): contador compartido entre
  instancias con respaldo en memoria si Redis cae. Falta activar `CABECERA_IP_CLIENTE=X-Real-IP` en Railway tras la prueba de humo.
- [x] **Tope mensual de evaluaciones con IA por usuario** premium (2026-11-06, rama `feature/tope-mensual-ia`, D17):
  `LIMITE_EVALUACIONES_IA_MENSUAL` (30 por defecto); al llegar al tope el reporte sale con el motor freemium.
- [x] **Apagado ordenado** (2026-11-06, rama `feature/apagado-ordenado`, D20): espera con tope en ApplicationStopping,
  reporte cortado queda reintentable y rescate periódico de los que quedaron en `generando`. `railway.json` con 200 s de drenado.
- [x] **CI (R12)** (2026-11-06, rama `ci/github-actions`): GitHub Actions corre `./gradlew test` (JDK 21, H2, sin
  servicios externos) en cada push a `main` y en cada PR; si falla sube el reporte de pruebas. Local: 265/265.
- [ ] **Ktlint y Detekt en CI**: requieren configurar reglas compatibles con las convenciones (archivos en MAYÚSCULAS,
  nombres en español) antes de activarlos; con la configuración por defecto fallarían desde el primer día.
- [ ] **Revisión de código** de las ramas antes de fusionar a `main`.
- [ ] **Aplicar la migración 022** (`rubrica_snap`, D24, rama `fix/banco-preguntas`) en Railway (en la BD local ya está), con
  respaldo, **antes** de desplegar esa rama (sin la columna fallan los endpoints de entrevista y el reporte), y volver
  a correrla una vez desplegada.
- [ ] **Al unir `feature/consentimiento-v1-1`** (D35, D37): aplicar `migrations/028_modelo_vision_semilla_sin_expresiones.sql`
  en Railway (idempotente, cuando quieran). Publicar la `v1.1` por la API con sus tres alcances
  (`estadisticas_uso`, `marketing`, `analisis_conducta_camara`; ver `docs/legal/CONSENTIMIENTO.md`) **después** de
  desplegar este backend y de publicar la app con el PR #21 (que incluye el #20). Antes, en la app: cambiar
  `ALCANCE_ANALYTICS` a `estadisticas_uso` en el PR #20 (hecho en las ramas locales de los PR #20 y #21 el
  2026-11-23, falta subirlo).
- [ ] **Migraciones que trajo `main`** (023 `version_modelo`, 024 consentimiento que sobrevive al borrar la cuenta,
  025 `prediccion_simulacion`, 026 `revision_texto_local`, 027 `llamada`): confirmar cuáles ya están en Railway y
  aplicar las que falten, en orden y antes de desplegar `DEV`. La de D37 pasó a ser la **028** para no repetir el
  número 023.
- [x] ~~**Bloquea publicar la v1.1 del consentimiento**~~ (`/vision/predecir` sin el permiso de cámara y el
  consentimiento de una cuenta eliminada sin plazo): resuelto en D38 (2026-11-23).
- [ ] **Antes de publicar la v1.1** (D38): aplicar la **029** en Railway y que la app registre
  `analisis_conducta_camara` al tocar "Acepto, activar cámara" (C09). Con la `v1.1` vigente y sin ese permiso, el
  backend no guarda métricas ni predicciones de la cámara.
- [ ] **Validar con un abogado el plazo de 5 años** (D38): que el art. 40 corra desde el borrado de la cuenta y que la
  vía contractual (art. 2515 del Código Civil) aplique. Revisar si la Agencia de Protección de Datos dicta
  instrucciones sobre plazos cuando empiece a operar (la Ley 21.719 rige desde el 15-10-2027, Ley 21.855).
- [x] ~~**`POST /pruebas/video` sin sesión**~~ (de `main`): ahora solo existe con `HABILITAR_PRUEBAS_VIDEO=true`,
  apagada por defecto y prohibida en Railway (D39, 2026-11-24).
- [x] ~~**Puerto 8093 en `application.yaml`**~~ (commit `f8d6d86` de `main`): Railway revisa `/ready` en el 8080, así
  que los 3 despliegues de `main` del 2026-11-23 fallaron y producción siguió con el PR #6 (`/pruebas/video` nunca
  llegó a producción). Vuelve a 8080 (2026-11-24); en local se usa `-P:ktor.deployment.port=8093`.
- [ ] **Antes de llevar `DEV` a `main`**: con el puerto correcto Railway sí despliega `main`. Aplicar antes en Railway las
  migraciones 023 a 029 en orden. Después de desplegar, comprobar que `POST /pruebas/video` responde 404 y, si el
  servicio tiene un volumen en el directorio de trabajo, revisar que `pruebas/` esté vacío.
- [ ] **Reescribir las respuestas ideales del banco al formato de la app** (D40): 255 abiertas en Railway (73 blandas
  y 4 de video con `S: T: A: R:`, 178 técnicas con resumen y pasos `1) 2)`), sin cambiar el contenido. Cambia datos de
  producción: con el visto bueno del usuario.
- [ ] **Revisor local sin las marcas de formato** (D40): `REVISOR_TEXTO_LIBRE` (backend) y su copia en la app cuentan
  "S:" o "1)" como palabras. Cambiarlos juntos (y los casos dorados) para no romper la paridad.
- [ ] **Pruebas del modelo de visión sin el `.onnx`**: `./gradlew test` completo falla en una máquina sin el modelo
  E14 (8 pruebas de `motor-vision` y `PruebaVisionDesacoplada`), porque `models/` no trae el `.onnx`. Decidir si el
  modelo se descarga con un script o si esas pruebas se saltan cuando falta.
- [x] **Ejecutar `src/DB/PROBAR_SEMILLA.ps1`** (D25): 7/7 en verde contra PostgreSQL 16 (2026-11-07).

## Media
- [ ] **Logs estructurados con id de solicitud** (correlacionar error del cliente con el log).
- [ ] **IA para premium en práctica y nivelación** (hoy solo freemium; la interfaz `EvaluadorRespuesta` lo permite).
- [ ] **Resumen de nivelación con IA** para premium (hoy determinista).
- [ ] **Transcripción de audio (STT)** para preguntas de video: hoy un clip sin transcripción no se evalúa.
  - Para la **llamada en vivo** ya existe el endpoint de transcripciones (D41, migración `030`); falta la app (pregunta visible, captura con `MotorDictado`, envío por respuesta y reporte) y aplicar la `030` en Railway.
- [x] Endpoint para que un admin vea costos de IA (2026-11-06, rama `feature/costos-ia-admin`): `GET /api/v1/admin/costos-ia`
  por día (UTC) y por modelo, con el costo estimado de las llamadas fallidas. El panel lo muestra en Dashboard, Informes
  y Generar con IA (`getCostosIa`, commit `f912f63` del panel, rama `feature/panel-admin-v2`, sin integrar en `main`).
- [x] `.env.example`: agregar `LIMITE_REGISTROS_POR_IP` y `LIMITE_RECUPERACIONES_POR_IP` (2026-11-06, con `CABECERA_IP_CLIENTE`).
- [x] **Mostrar al usuario premium cuántas evaluaciones con IA le quedan** en el mes (2026-11-17, rama
  `feature/cierre-pendientes`, D29): `GET /billing/status` y el canje traen `reportes_ia_limite`,
  `reportes_ia_restantes` y `reportes_ia_renovacion`. Android lo muestra en Perfil › Mi suscripción con la fecha en
  UTC (`textoCupoReportesIa`, prueba `CupoReportesIaTest`; rama `feature/offline-automatico-y-reportes-ia` de la app,
  sin integrar).
- [ ] **Descontar del tope las llamadas pagadas que responden mal**: desde 2026-11-06 sus tokens y costo quedan en el
  reporte (modo freemium) y aparecen en `GET /api/v1/admin/costos-ia` como `fallidas`; falta decidir si descuentan cupo.
- [ ] **Llamadas pagadas que no llegan a guardarse**: si el LLM ya respondió pero el intento se corta (apagado, rescate,
  error posterior), su costo no queda registrado. Requiere una tabla de uso de IA por llamada.
- [x] **IP del consentimiento** (2026-11-06, rama `feature/ip-consentimiento-y-limites`): `ip_origen` usa la misma IP
  que el límite por IP (`ipDelCliente()`, resuelta una vez por solicitud): sin DNS inverso y, con `CABECERA_IP_CLIENTE`,
  la del cliente y no la del proxy.
- [ ] **Límite por IP en `/auth/login` y `/auth/reset-password`**: **solo después de activar `CABECERA_IP_CLIENTE`**.
  Mientras todos lleguen con la IP del proxy, un límite por IP en el login sería un tope global: una sala de clases
  bloquearía el ingreso de todos. Hoy el login ya tiene bloqueo por correo (5 intentos) y el código de recuperación,
  tope de intentos por código.
- [ ] **Correo de recuperación sin reintento**: si el envío se corta por un apagado, no se reenvía solo (el usuario pide otro).
- [ ] **Entrevistas finalizadas hace más de 24 h sin reporte** (datos anteriores a la Fase 7 o caídas largas): no las
  rescata la tarea periódica; decidir un relleno único por SQL.
- [x] **Tope de gasto en la generación de preguntas con IA** (2026-11-07, rama `fix/banco-preguntas`, D23):
  `LIMITE_GASTO_GENERACION_IA_MENSUAL_USD` (5 USD/mes UTC, global) → `429 tope_generacion_ia_alcanzado`, y límite por IP
  `LIMITE_GENERACIONES_IA_POR_IP`. Quedan abiertos los puntos siguientes sin marcar.
- [ ] **Tope de generación por admin**: hoy es global porque `pregunta_generacion_ia` no guarda quién pidió la
  generación; requiere una columna `solicitado_por` (migración) y decidir el reparto.
- [ ] **Reserva previa del tope de generación**: sin reserva, dos generaciones simultáneas pueden pasar el tope en lo
  que cueste una de ellas (el tope de reportes, D17, sí reserva).
- [ ] **Cortocircuito abierto auditado como fallida**: cuando la política del LLM tiene el cortocircuito abierto
  (`*_no_disponible`), la generación se registra en `pregunta_generacion_ia` como fallida aunque no hubo llamada al
  proveedor (sin tokens, así que no suma gasto, pero ensucia la auditoría y el conteo de `fallidas`).
- [x] **Panel admin: gasto del mes frente al tope** de generación (lado backend, 2026-11-17, rama
  `feature/cierre-pendientes`, D28): `topeGeneracionPreguntas` en `GET /api/v1/admin/costos-ia`. El panel lo muestra
  en Informes y en Generar con IA (`TopeGeneracionIa.jsx`) y resumido en el Dashboard (prueba
  `tests/topeGeneracion.test.mjs`; rama `feature/tope-gasto-ia` de Front-web-APPENTREVISTA, sin integrar).
- [x] **Panel admin: texto de `GenerarPreguntas.jsx`** alineado con D23 (rama `fix/textos-costos-ia` del panel, sin
  push): fallidas con tokens, `provider_timeout` y el 429 del tope.
- [ ] **Estimar el costo de un `provider_timeout`** para el tope (hoy cuenta 0: no hay tokens, aunque el proveedor
  pudo cobrar la llamada).
- [x] **Compra de Google Play pagada desde otra cuenta de la app** (2026-11-17, rama `feature/cierre-pendientes`, D27):
  `409 compra_ya_registrada` si `obfuscatedExternalAccountId` no es el hash de la cuenta. Quedan abiertos los dos
  puntos siguientes sin marcar.
- [ ] **Liberar un token de compra tomado por otra cuenta** antes de D27 (app antigua sin filtro): hoy el dueño legítimo
  sigue recibiendo 409. Opción estudiada: si la cuenta ofuscada coincide, quitarle el token a la otra cuenta en la
  misma transacción (le quita un premium que no pagó). Requiere decisión.
- [ ] **Migrar a `purchases.subscriptionsv2.get`** (Google marca v3 como obsoleta): la cuenta que pagó pasa a
  `externalAccountIdentifiers.obfuscatedExternalAccountId` y hay que seguir leyéndola desde ahí.
- [x] **Prueba del hash de la cuenta en la app Android** (2026-11-17, rama `feature/offline-automatico-y-reportes-ia`
  de la app, sin integrar): `FlujoCompraTest` prueba `ServicioPagos.cuentaOfuscada` con el mismo vector fijo que
  `PRUEBA_SERVICIO_SUSCRIPCION` (`3f2504e0-…` → `d1bfaf4a…`), para que un cambio en la app no deje sin premium a
  quien pagó.
- [ ] **Limpiar las BD ya contaminadas por la semilla vieja** (preguntas y opciones duplicadas, D25): decidir un SQL
  único, **con respaldo**, que conserve la copia a la que apuntan los snapshots e historial.

## Baja
- [ ] Revisar dependencias sin uso (`poi-ooxml`, `bcrypt`, `google-api-client:2.+` con versión dinámica).
- [ ] Tablas del módulo de visión (`modelo_vision_ia`, `frame_entrenamiento`, `prediccion_vision`) sin uso: decidir si se mantienen.
- [ ] Unificar el filtro `--tests` de Gradle (hoy no encuentra las clases de prueba).

Relacionado: [[Riesgos]] · [[Decisiones]]
