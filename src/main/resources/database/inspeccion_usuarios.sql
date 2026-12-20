CREATE TABLE IF NOT EXISTS inspeccion_usuarios (
  Id_Inspeccion_Usuario CHAR(36) NOT NULL,
  Id_Inspeccion CHAR(38) NOT NULL,
  Id_User CHAR(36) NOT NULL,
  Origen VARCHAR(10) NOT NULL,
  Creado_Por CHAR(38) NULL,
  Fecha_Creacion DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  PRIMARY KEY (Id_Inspeccion_Usuario),
  UNIQUE KEY uq_inspeccion_usuarios_inspeccion_usuario (Id_Inspeccion, Id_User),
  KEY idx_inspeccion_usuarios_usuario (Id_User),
  CONSTRAINT fk_inspeccion_usuarios_inspeccion
    FOREIGN KEY (Id_Inspeccion) REFERENCES inspecciones (Id_Inspeccion) ON DELETE CASCADE,
  CONSTRAINT chk_inspeccion_usuarios_origen CHECK (Origen IN ('MANUAL','LEGACY'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
