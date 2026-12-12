-- 032: Marca los reportes generados antes de las correcciones de cálculo corporal (S1/S2)
-- con version_calculo = 1 y agrega un aviso en detalle_corporal.observaciones (D50).
-- Idempotente: puede ejecutarse más de una vez sin duplicar el aviso ni alterar reportes nuevos.

ALTER TABLE reporte_entrevista
    ADD COLUMN IF NOT EXISTS version_calculo SMALLINT NOT NULL DEFAULT 1;

ALTER TABLE reporte_entrevista
    ALTER COLUMN version_calculo SET DEFAULT 2;

UPDATE reporte_entrevista
SET detalle_corporal = jsonb_set(
    detalle_corporal,
    '{observaciones}',
    jsonb_build_array(
        'Reporte generado con una versión anterior del cálculo corporal; las duraciones y conteos pueden diferir de la versión actual.'
    ) || COALESCE(detalle_corporal->'observaciones', '[]'::jsonb),
    true
)
WHERE version_calculo = 1
  AND detalle_corporal IS NOT NULL
  AND NOT (
      COALESCE(detalle_corporal->'observaciones', '[]'::jsonb)
      @> jsonb_build_array(
          'Reporte generado con una versión anterior del cálculo corporal; las duraciones y conteos pueden diferir de la versión actual.'
      )
  );
