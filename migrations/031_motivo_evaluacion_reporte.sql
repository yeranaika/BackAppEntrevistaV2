-- 031: Guarda el motivo cuando el reporte se genera en modo estándar (freemium) en vez de IA (S3).
ALTER TABLE reporte_entrevista
    ADD COLUMN IF NOT EXISTS motivo_evaluacion TEXT;
