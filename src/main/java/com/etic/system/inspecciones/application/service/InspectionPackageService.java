package com.etic.system.inspecciones.application.service;

import com.etic.system.config.StorageProperties;
import com.etic.system.reportes.plantillas.application.ReportTemplateService;
import com.etic.system.shared.domain.exception.BusinessValidationException;
import com.etic.system.shared.domain.exception.ResourceNotFoundException;
import com.etic.system.shared.util.DateValueNormalizer;
import com.etic.system.inspecciones.usuarios.InspectionUserAssignmentRepository;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.apache.poi.xssf.usermodel.DefaultIndexedColorMap;
import org.apache.poi.xssf.usermodel.XSSFCellStyle;
import org.apache.poi.xssf.usermodel.XSSFColor;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

@Service
public class InspectionPackageService {
	private static final String VISUAL_INSPECTION_TYPE_ID = "0D32B333-76C3-11D3-82BF-00104BC75DC2";

	private static final Set<String> ALLOWED_IMPORT_PATHS = Set.of(
		"inspection/inspecciones.json",
		"inspection/inspecciones_det.json",
		"inspection/datos_reporte.json",
		"inspection/problemas.json",
		"inspection/linea_base.json",
		"inspection/historial_problemas.json",
		"context/ubicaciones.json",
		"context/sitio_contactos.json"
	);
	private static final String ADMIN_ASSIGNMENTS_PATH = "administrative/inspeccion_usuarios.json";
	private static final Set<String> ADMIN_CONTEXT_PATHS = Set.of("context/sitios.json","context/clientes.json","context/grupos_sitios.json");
	private static final Set<String> DELETE_ENABLED_PATHS = Set.of(
		"inspection/inspecciones_det.json",
		"context/ubicaciones.json"
	);
	private static final String UPSERT = "UPSERT";
	private static final String UPSERT_DELETE = "UPSERT_DELETE";
	private static final Map<String, ReportReference> PROBLEM_REPORT_REFERENCES = Map.ofEntries(
		Map.entry("Id_Tipo_Inspeccion", new ReportReference("Tipo de inspección", "tipo_inspecciones", "Id_Tipo_Inspeccion", "Tipo_Inspeccion")),
		Map.entry("Id_Sitio", new ReportReference("Sitio", "sitios", "Id_Sitio", "Sitio")),
		Map.entry("Id_Inspeccion", new ReportReference("Inspección", "inspecciones", "Id_Inspeccion", "No_Inspeccion")),
		Map.entry("Id_Ubicacion", new ReportReference("Ubicación", "ubicaciones", "Id_Ubicacion", "Ubicacion")),
		Map.entry("Id_Fabricante", new ReportReference("Fabricante", "fabricantes", "Id_Fabricante", "Fabricante")),
		Map.entry("Id_Falla", new ReportReference("Falla", "fallas", "Id_Falla", "Falla")),
		Map.entry("Id_Equipo", new ReportReference("Equipo", "equipos", "Id_Equipo", "Equipo")),
		Map.entry("Id_Recomendacion", new ReportReference("Recomendación", "recomendaciones", "Id_Recomendacion", "Recomendacion")),
		Map.entry("Id_Causa_Raiz", new ReportReference("Causa principal", "causa_principal", "Id_Causa_Raiz", "Causa_Raiz")),
		Map.entry("Id_Severidad", new ReportReference("Severidad", "severidades", "Id_Severidad", "Severidad")),
		Map.entry("Creado_Por", new ReportReference("Creado por", "usuarios", "Id_Usuario", "Nombre")),
		Map.entry("Modificado_Por", new ReportReference("Modificado por", "usuarios", "Id_Usuario", "Nombre"))
	);
	private static final Set<String> PROBLEM_REPORT_INTERNAL_IDS = Set.of("Id_Problema", "Id_Inspeccion_Det");

	private final JdbcTemplate jdbcTemplate;
	private final JdbcClient jdbcClient;
	private final ObjectMapper objectMapper;
	private final ReportTemplateService reportTemplateService;
	private final Path exportsDirectory;
	private final InspectionUserAssignmentRepository userAssignments;

	public InspectionPackageService(
		JdbcTemplate jdbcTemplate,
		JdbcClient jdbcClient,
		ObjectMapper objectMapper,
		ReportTemplateService reportTemplateService,
		StorageProperties storageProperties,
		InspectionUserAssignmentRepository userAssignments
	) {
		this.jdbcTemplate = jdbcTemplate;
		this.jdbcClient = jdbcClient;
		this.objectMapper = objectMapper;
		this.reportTemplateService = reportTemplateService;
		this.exportsDirectory = storageProperties.basePath().resolve("inspecciones").resolve("exportaciones").normalize();
		this.userAssignments = userAssignments;
	}

	public ExportedInspectionPackage exportInspection(String inspectionId, String siteId, String fileName) {
		return exportInspection(inspectionId,siteId,fileName,PackageTarget.ANDROID);
	}

	public ExportedInspectionPackage exportInspection(String inspectionId, String siteId, String fileName, PackageTarget target) {
		String safeFileName = sanitizeExportFileName(fileName);
		ensureExportsDirectory();
		Path exportPath = exportsDirectory.resolve(safeFileName).normalize();
		validateInsideExports(exportPath);
		try {
			Files.deleteIfExists(exportPath);
		} catch (IOException exception) {
			throw new BusinessValidationException("No fue posible reemplazar el paquete de exportación anterior");
		}

		Map<String, byte[]> entries = new LinkedHashMap<>();
		Map<String, Object> selectedInspection = exportSingleRow("inspecciones", "Id_Inspeccion = ?", inspectionId);
		if (selectedInspection == null) {
			throw new ResourceNotFoundException("No se encontró la inspección seleccionada para exportar");
		}

		Map<String, Object> selectedSite = exportSingleRow("sitios", "Id_Sitio = ?", siteId);
		if (selectedSite == null) {
			throw new BusinessValidationException("No se encontró el sitio seleccionado para exportar");
		}

		String clientId = asString(selectedSite.get("Id_Cliente"));
		String siteGroupId = asString(selectedSite.get("Id_Grupo_Sitios"));
		Map<String, Object> selectedClient = exportSingleRow("clientes", "Id_Cliente = ?", clientId);
		Map<String, Object> selectedSiteGroup = exportSingleRow("grupos_sitios", "Id_Grupo_Sitios = ?", siteGroupId);
		if (selectedClient == null || selectedSiteGroup == null) {
			throw new BusinessValidationException("No se encontró el contexto completo del sitio para exportar");
		}

		List<String> globalTables = configuredGlobalExportTables();
		entries.put("globals/export_table_scope.json", jsonBytes(payload(
			"export_table_scope",
			"GLOBAL_METADATA",
			Map.of("enabled", 1, "scope", "GLOBAL"),
			jdbcTemplate.queryForList("SELECT * FROM export_table_scope WHERE enabled = 1 AND scope = 'GLOBAL'")
		)));
		for (String tableName : globalTables) {
			List<Map<String, Object>> rows = exportRows(tableName, null);
			entries.put("globals/" + tableName + ".json", jsonBytes(payload(tableName, "GLOBAL", Map.of(), rows)));
		}

		if (tableExists("inspecciones")) {
			entries.put("inspection/inspecciones.json", jsonBytes(payload(
				"inspecciones",
				"INSPECTION",
				Map.of("Id_Sitio", siteId),
				exportRows("inspecciones", "Id_Sitio = ?", siteId),
				List.of()
			)));
		}
		if (tableExists("inspecciones_det")) {
			entries.put("inspection/inspecciones_det.json", jsonBytes(payload(
				"inspecciones_det",
				"INSPECTION",
				Map.of("Id_Sitio", siteId),
				exportRows("inspecciones_det", "Id_Sitio = ?", siteId),
				List.of()
			)));
		}
		if (tableExists("datos_reporte")) {
			entries.put("inspection/datos_reporte.json", jsonBytes(payload(
				"datos_reporte",
				"INSPECTION",
				Map.of("Id_Inspeccion", inspectionId),
				exportRows("datos_reporte", "Id_Inspeccion = ?", inspectionId),
				List.of()
			)));
		}
		if (tableExists("problemas")) {
			entries.put("inspection/problemas.json", jsonBytes(payload(
				"problemas",
				"INSPECTION",
				Map.of("Id_Sitio", siteId),
				exportRows("problemas", "Id_Sitio = ?", siteId),
				List.of()
			)));
		}
		if (tableExists("linea_base")) {
			entries.put("inspection/linea_base.json", jsonBytes(payload(
				"linea_base",
				"INSPECTION",
				Map.of("Id_Sitio", siteId),
				exportRows("linea_base", "Id_Sitio = ?", siteId),
				List.of()
			)));
		}
		if (tableExists("historial_problemas")) {
			entries.put("inspection/historial_problemas.json", jsonBytes(payload(
				"historial_problemas",
				"INSPECTION",
				Map.of("Id_Sitio", siteId),
				exportRows("historial_problemas", "Id_Problema IN (SELECT Id_Problema FROM problemas WHERE Id_Sitio = ?)", siteId),
				List.of()
			)));
		}
		if (tableExists("ubicaciones")) {
			entries.put("context/ubicaciones.json", jsonBytes(payload(
				"ubicaciones",
				"CONTEXT",
				Map.of("Id_Sitio", siteId),
				exportRows("ubicaciones", "Id_Sitio = ?", siteId),
				List.of()
			)));
		}
		if (tableExists("sitio_contactos")) {
			entries.put("context/sitio_contactos.json", jsonBytes(payload(
				"sitio_contactos",
				"CONTEXT",
				Map.of("Id_Sitio", siteId),
				exportRows("sitio_contactos", "Id_Sitio = ?", siteId),
				List.of()
			)));
		}

		entries.put("context/sitios.json", jsonBytes(payload("sitios", "CONTEXT", Map.of("Id_Sitio", siteId), List.of(selectedSite), List.of())));
		entries.put("context/clientes.json", jsonBytes(payload("clientes", "CONTEXT", Map.of("Id_Cliente", clientId), List.of(selectedClient), List.of())));
		entries.put("context/grupos_sitios.json", jsonBytes(payload("grupos_sitios", "CONTEXT", Map.of("Id_Grupo_Sitios", siteGroupId), List.of(selectedSiteGroup), List.of())));
		if(target==PackageTarget.ADMINISTRATIVE){
			List<Map<String,Object>> rows=userAssignments.findAssignments(inspectionId).stream().map(value->Map.<String,Object>of("Id_Inspeccion",inspectionId,"Id_User",value.idUser(),"Origen",value.origin())).toList();
			entries.put(ADMIN_ASSIGNMENTS_PATH,jsonBytes(payload("inspeccion_usuarios","ADMINISTRATIVE",Map.of("Id_Inspeccion",inspectionId),rows,List.of())));
		}

		for (Path templatePath : reportTemplateService.filesForExport()) {
			try {
				entries.put("templates/" + templatePath.getFileName(), Files.readAllBytes(templatePath));
			} catch (IOException exception) {
				throw new BusinessValidationException("No fue posible incluir una plantilla de reportes en el paquete");
			}
		}

		Map<String, Object> manifest = new LinkedHashMap<>();
		manifest.put("package_type", target==PackageTarget.ADMINISTRATIVE?"inspection_administrative":"inspection_export");
		manifest.put("format_version", 1);
		manifest.put("schema_version", target==PackageTarget.ADMINISTRATIVE?3:2);
		manifest.put("source_system", "etic-springboot");
		manifest.put("target_system", target==PackageTarget.ADMINISTRATIVE?"etic-online":"etic-kotlin");
		if(target==PackageTarget.ADMINISTRATIVE)manifest.put("delta_mode",UPSERT);
		manifest.put("exported_at", Instant.now().toString());
		manifest.put("file_name", safeFileName);
		Map<String, Object> manifestInspection = new LinkedHashMap<>();
		manifestInspection.put("id_inspeccion", Objects.requireNonNullElse(selectedInspection.get("Id_Inspeccion"), inspectionId));
		manifestInspection.put("no_inspeccion", selectedInspection.get("No_Inspeccion"));
		manifestInspection.put("id_sitio", Objects.requireNonNullElse(selectedInspection.get("Id_Sitio"), siteId));
		manifestInspection.put("id_cliente", selectedInspection.get("Id_Cliente"));
		manifestInspection.put("id_grupo_sitios", selectedInspection.get("Id_Grupo_Sitios"));
		manifest.put("inspection", manifestInspection);
		manifest.put("current_inspection_id", inspectionId);
		manifest.put("files", new ArrayList<>(entries.keySet()));
		manifest.put("media_included", false);
		manifest.put("checksum_file", "checksums.json");

		byte[] manifestBytes = jsonBytes(manifest);
		Map<String, String> checksums = new LinkedHashMap<>();
		entries.forEach((path, content) -> checksums.put(path, "sha256:" + sha256(content)));
		checksums.put("manifest.json", "sha256:" + sha256(manifestBytes));
		byte[] checksumsBytes = jsonBytes(checksums);

		try (ZipOutputStream zipOutputStream = new ZipOutputStream(Files.newOutputStream(exportPath))) {
			for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
				writeZipEntry(zipOutputStream, entry.getKey(), entry.getValue());
			}
			writeZipEntry(zipOutputStream, "manifest.json", manifestBytes);
			writeZipEntry(zipOutputStream, "checksums.json", checksumsBytes);
		} catch (IOException exception) {
			throw new BusinessValidationException("No fue posible crear el paquete ZIP de la inspección");
		}

		return new ExportedInspectionPackage(safeFileName, exportPath.toAbsolutePath().toString());
	}

	public Resource exportResource(String fileName) {
		ensureExportsDirectory();
		Path file = exportsDirectory.resolve(Path.of(fileName).getFileName()).normalize();
		validateInsideExports(file);
		if (!Files.exists(file) || !Files.isRegularFile(file)) {
			throw new ResourceNotFoundException("No se encontró el archivo de exportación solicitado");
		}
		return new FileSystemResource(file);
	}

	@Transactional
	public ImportInspectionResult importInspectionResult(String expectedInspectionId, MultipartFile file) {
		return importInspectionResult(expectedInspectionId,file,null);
	}

	@Transactional
	public ImportInspectionResult importInspectionResult(String expectedInspectionId, MultipartFile file,String actor) {
		if (file == null || file.isEmpty()) {
			throw new BusinessValidationException("Selecciona un paquete ZIP válido para importar");
		}
		String extension = extension(Objects.requireNonNullElse(file.getOriginalFilename(), ""));
		if (!"zip".equals(extension)) {
			throw new BusinessValidationException("Solo se permiten paquetes ZIP para la importación");
		}

		Map<String, byte[]> zipEntries = readZipEntries(file);
		Map<String, Object> manifest = parseJsonRequired(zipEntries, "manifest.json");
		Map<String, String> checksums = parseJsonRequired(zipEntries, "checksums.json");

		String packageType = asString(manifest.get("package_type"));
		boolean administrative="inspection_administrative".equals(packageType);
		if (!"inspection_result".equals(packageType)&&!administrative) {
			throw new BusinessValidationException("El paquete seleccionado no corresponde a un resultado de inspección");
		}
		if(administrative&&(!Integer.valueOf(1).equals(manifest.get("format_version"))||!Integer.valueOf(3).equals(manifest.get("schema_version"))))
			throw new BusinessValidationException("La versión del paquete administrativo no es compatible");
		validateInspectionIdentity(manifest, expectedInspectionId);
        String expectedSiteId = asString(singleRow("SELECT Id_Sitio FROM inspecciones WHERE Id_Inspeccion = ?", expectedInspectionId).get("Id_Sitio"));
        if (expectedSiteId == null || expectedSiteId.isBlank()) {
            throw new BusinessValidationException("La inspección no tiene un sitio válido para importar");
        }

		String deltaMode = asString(manifest.getOrDefault("delta_mode", UPSERT)).toUpperCase(Locale.ROOT);
		if (!UPSERT.equals(deltaMode) && !UPSERT_DELETE.equals(deltaMode)) {
			throw new BusinessValidationException("El delta_mode del paquete no es compatible");
		}

		@SuppressWarnings("unchecked")
		List<String> filesInManifest = (List<String>) manifest.get("files");
		if (filesInManifest == null) {
			throw new BusinessValidationException("El manifest no contiene la lista de archivos");
		}

		validateChecksums(zipEntries, checksums, filesInManifest);

		List<String> processedPaths = new ArrayList<>();
		List<String> configuredGlobalTables = configuredGlobalExportTables();
		Map<String, TableMeta> tableMetadata = new HashMap<>();
		for (String path : filesInManifest) {
			boolean regularPath=isAllowedImportPath(path,configuredGlobalTables)||(administrative&&ADMIN_CONTEXT_PATHS.contains(path));
			if (!(administrative&&ADMIN_ASSIGNMENTS_PATH.equals(path))&&!regularPath) {
				throw new BusinessValidationException("El paquete contiene un archivo no permitido: " + path);
			}
			if(administrative&&!ADMIN_ASSIGNMENTS_PATH.equals(path))continue;
			if (isTemplatePath(path)) {
				continue;
			}
			if(ADMIN_ASSIGNMENTS_PATH.equals(path)){
				importAdministrativeAssignments(parseJsonRequired(zipEntries,path),expectedInspectionId,actor);
				processedPaths.add(path);continue;
			}
			Map<String, Object> payload = parseJsonRequired(zipEntries, path);
			String tableName = asString(payload.get("table"));
			if (tableName == null || tableName.isBlank()) {
				throw new BusinessValidationException("Uno de los archivos del paquete no declara su tabla");
			}
            String expectedTable = path.substring(path.lastIndexOf('/') + 1, path.length() - ".json".length());
            if (!expectedTable.equals(tableName)) {
                throw new BusinessValidationException("La tabla declarada no corresponde al archivo " + path);
            }
            if (!tableExists(tableName)) {
                throw new BusinessValidationException("Falta la tabla requerida por el paquete: " + tableName);
            }
            applyPayload(tableName, payload, UPSERT_DELETE.equals(deltaMode) && isDeleteEnabled(path, configuredGlobalTables),
                ALLOWED_IMPORT_PATHS.contains(path) ? expectedSiteId : null, expectedInspectionId,
                tableMetadata.computeIfAbsent(tableName, this::tableMeta));
			processedPaths.add(path);
		}

		return new ImportInspectionResult(processedPaths.size(), processedPaths);
	}

	@SuppressWarnings("unchecked")
	private void importAdministrativeAssignments(Map<String,Object> payload,String inspectionId,String actor){
		if(!"inspeccion_usuarios".equals(asString(payload.get("table"))))throw new BusinessValidationException("El archivo administrativo no declara la tabla inspeccion_usuarios");
		Object rawRows=payload.get("rows");if(!(rawRows instanceof List<?> rows))throw new BusinessValidationException("El archivo administrativo no contiene una lista de asignaciones");
		Map<String,InspectionUserAssignmentRepository.UserAssignment> unique=new LinkedHashMap<>();
		for(Object raw:rows){if(!(raw instanceof Map<?,?> row))throw new BusinessValidationException("El archivo administrativo contiene una asignación inválida");String user=asString(row.get("Id_User"));String origin=asString(row.get("Origen"));if(user==null||user.isBlank()||user.length()>36||(!"MANUAL".equals(origin)&&!"LEGACY".equals(origin)))throw new BusinessValidationException("El archivo administrativo contiene una asignación inválida");unique.putIfAbsent(user.toLowerCase(Locale.ROOT),new InspectionUserAssignmentRepository.UserAssignment(user,origin));}
		userAssignments.insertImported(inspectionId,unique.values(),actor);
	}

	public Resource generateProblemsReport(String inspectionId, String startDate, String endDate) {
		Map<String, Object> inspection = singleRow(
			"SELECT i.No_Inspeccion, s.Sitio, c.Razon_Social FROM inspecciones i " +
				"LEFT JOIN sitios s ON s.Id_Sitio = i.Id_Sitio " +
				"LEFT JOIN clientes c ON c.Id_Cliente = i.Id_Cliente " +
				"WHERE i.Id_Inspeccion = ?",
			inspectionId
		);
		if (inspection == null) {
			throw new ResourceNotFoundException("No se encontró la inspección solicitada para generar el reporte");
		}

		ensureExportsDirectory();
		String siteName = sanitizeFragment(asString(inspection.get("Sitio")));
		String fileName = "ETIC_LISTADO_DE_PROBLEMAS_" + siteName + "_INSPECCION_" + Objects.toString(inspection.get("No_Inspeccion"), "") + ".xlsx";
		Path reportPath = exportsDirectory.resolve(fileName).normalize();
		validateInsideExports(reportPath);

		List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
			SELECT p.Id_Tipo_Inspeccion, p.Numero_Problema, ti.Tipo_Inspeccion,
			       p.Ruta, s.Severidad, p.Problem_Temperature, p.Reference_Temperature,
			       p.Estatus_Problema, p.Es_Cronico, p.Fecha_Creacion,
			       p.Component_Comment, p.Ir_File
			FROM problemas p
			LEFT JOIN tipo_inspecciones ti ON ti.Id_Tipo_Inspeccion = p.Id_Tipo_Inspeccion
			LEFT JOIN severidades s ON s.Id_Severidad = p.Id_Severidad
			WHERE p.Id_Inspeccion = ? AND p.Estatus = 'Activo'
			ORDER BY p.Id_Tipo_Inspeccion, p.Numero_Problema
			""", inspectionId);

		Path templatePath = reportTemplateService.filesForExport().stream()
			.filter(path -> path.getFileName().toString().equalsIgnoreCase("LISTA_PROBLEMAS.xlsx"))
			.findFirst()
			.orElseThrow(() -> new BusinessValidationException("No se encontró la plantilla lista_problemas.xlsx en plantillas de reportes"));

		try (InputStream templateInputStream = Files.newInputStream(templatePath);
			 XSSFWorkbook workbook = (XSSFWorkbook) WorkbookFactory.create(templateInputStream)) {
			Sheet sheet = workbook.getSheetAt(0);
			XSSFCellStyle imageColumnStyle = (XSSFCellStyle) sheet.getColumnStyle(12);
			XSSFCellStyle visualImageStyle = workbook.createCellStyle();
			visualImageStyle.cloneStyleFrom(imageColumnStyle);
			var baseFont = workbook.getFontAt(imageColumnStyle.getFontIndex());
			var whiteFont = workbook.createFont();
			whiteFont.getCTFont().set(baseFont.getCTFont());
			whiteFont.setColor(new XSSFColor(new byte[]{(byte) 0xFF, (byte) 0xFF, (byte) 0xFF}, new DefaultIndexedColorMap()));
			visualImageStyle.setFont(whiteFont);

			String inspectionNumber = Objects.toString(inspection.get("No_Inspeccion"), "");
			String clientName = Objects.toString(inspection.get("Razon_Social"), "");
			String originalSiteName = Objects.toString(inspection.get("Sitio"), "");
			setCellValue(sheet, 3, 11, "Cliente: " + clientName + " / " + originalSiteName);
			setCellValue(sheet, 4, 11, "Fecha Servicio: " + formatServiceDate(startDate, endDate));

			int rowNumber = 8;
			for (Map<String, Object> problem : rows) {
				setCellValue(sheet, rowNumber, 0, inspectionNumber);
				setCellValue(sheet, rowNumber, 1, formatValue(problem.get("Numero_Problema")));
				setCellValue(sheet, rowNumber, 2, originalSiteName);
				setCellValue(sheet, rowNumber, 3, formatValue(problem.get("Tipo_Inspeccion")));
				setCellValue(sheet, rowNumber, 4, formatValue(problem.get("Ruta")));
				setCellValue(sheet, rowNumber, 5, formatValue(problem.get("Severidad")));
				setCellValue(sheet, rowNumber, 6, formatValue(problem.get("Problem_Temperature")));
				setCellValue(sheet, rowNumber, 7, formatValue(problem.get("Reference_Temperature")));
				setCellValue(sheet, rowNumber, 8, formatValue(problem.get("Estatus_Problema")));
				setCellValue(sheet, rowNumber, 9, formatValue(problem.get("Es_Cronico")));
				setCellValue(sheet, rowNumber, 10, formatReportDate(problem.get("Fecha_Creacion")));
				setCellValue(sheet, rowNumber, 11, formatValue(problem.get("Component_Comment")));
				Cell imageCell = getOrCreateRow(sheet, rowNumber).getCell(12);
				if (imageCell == null) imageCell = getOrCreateRow(sheet, rowNumber).createCell(12);
				imageCell.setCellStyle(VISUAL_INSPECTION_TYPE_ID.equalsIgnoreCase(formatValue(problem.get("Id_Tipo_Inspeccion"))) ? visualImageStyle : imageColumnStyle);
				imageCell.setCellValue(formatValue(problem.get("Ir_File")));
				rowNumber++;
			}
			try (var outputStream = Files.newOutputStream(reportPath)) {
				workbook.write(outputStream);
			}
		} catch (IOException exception) {
			throw new BusinessValidationException("No fue posible generar el reporte de problemas");
		}
		return new FileSystemResource(reportPath);
	}

	private void setCellValue(Sheet sheet, int rowIndex, int columnIndex, String value) {
		Row row = getOrCreateRow(sheet, rowIndex);
		Cell cell = row.getCell(columnIndex);
		if (cell == null) cell = row.createCell(columnIndex);
		cell.setCellValue(value);
	}

	private String formatReportDate(Object value) {
		if (value == null) return "";
		String date = value.toString();
		if (date.length() >= 10) date = date.substring(0, 10);
		try { return LocalDate.parse(date).format(DateTimeFormatter.ofPattern("dd/MM/yyyy")); }
		catch (RuntimeException ignored) { return date; }
	}

	private String formatServiceDate(String startValue, String endValue) {
		try {
			LocalDate start = LocalDate.parse(startValue.substring(0, 10));
			LocalDate end = LocalDate.parse(endValue.substring(0, 10));
			String[] months = {"enero", "febrero", "marzo", "abril", "mayo", "junio", "julio", "agosto", "septiembre", "octubre", "noviembre", "diciembre"};
			if (start.equals(end)) return start.getDayOfMonth() + " de " + months[start.getMonthValue() - 1] + " del " + start.getYear();
			return "Del " + start.getDayOfMonth() + " de " + months[start.getMonthValue() - 1] + " al " + end.getDayOfMonth() + " de " + months[end.getMonthValue() - 1] + " del " + end.getYear();
		} catch (RuntimeException ignored) {
			return startValue == null || startValue.isBlank() ? Objects.toString(endValue, "") : startValue;
		}
	}

	private void replacePlaceholders(Workbook workbook, Map<String, String> replacements) {
		for (Sheet sheet : workbook) {
			for (Row row : sheet) {
				for (Cell cell : row) {
					if (cell.getCellType() != org.apache.poi.ss.usermodel.CellType.STRING) {
						continue;
					}
					String value = cell.getStringCellValue();
					for (Map.Entry<String, String> replacement : replacements.entrySet()) {
						value = value.replace(replacement.getKey(), replacement.getValue());
					}
					cell.setCellValue(value);
				}
			}
		}
	}

	private int findProblemsMarkerRow(Sheet sheet) {
		for (Row row : sheet) {
			for (Cell cell : row) {
				if (cell.getCellType() == org.apache.poi.ss.usermodel.CellType.STRING) {
					String value = cell.getStringCellValue().toLowerCase(Locale.ROOT);
					if (value.contains("{{problemas}}") || value.contains("{{datos}}")) {
						clearRow(row);
						return row.getRowNum();
					}
				}
			}
		}
		return Math.max(sheet.getLastRowNum() + 2, 0);
	}

	private void writeProblemsTable(Sheet sheet, int startRow, List<String> headers, List<Map<String, Object>> rows) {
		Row headerRow = getOrCreateRow(sheet, startRow);
		for (int column = 0; column < headers.size(); column++) {
			headerRow.createCell(column).setCellValue(headers.get(column));
		}

		for (int rowIndex = 0; rowIndex < rows.size(); rowIndex++) {
			Row row = getOrCreateRow(sheet, startRow + rowIndex + 1);
			Map<String, Object> values = rows.get(rowIndex);
			for (int column = 0; column < headers.size(); column++) {
				writeCell(row.createCell(column), values.get(headers.get(column)));
			}
		}

		for (int column = 0; column < headers.size(); column++) {
			sheet.autoSizeColumn(column);
		}
	}

	private List<Map<String, Object>> resolveProblemReportReferences(List<Map<String, Object>> rows) {
		Map<ReportReference, Map<Object, Object>> catalogs = new HashMap<>();
		for (ReportReference reference : new LinkedHashSet<>(PROBLEM_REPORT_REFERENCES.values())) {
			if (!tableExists(reference.table())) {
				continue;
			}
			Map<Object, Object> values = new HashMap<>();
			for (Map<String, Object> record : jdbcTemplate.queryForList(
				"SELECT " + reference.idColumn() + " AS id, " + reference.labelColumn() + " AS label FROM " + reference.table()
			)) {
				values.put(record.get("id"), record.get("label"));
			}
			catalogs.put(reference, values);
		}

		return rows.stream().map(row -> {
			Map<String, Object> resolved = new LinkedHashMap<>();
			for (Map.Entry<String, Object> entry : row.entrySet()) {
				if (PROBLEM_REPORT_INTERNAL_IDS.contains(entry.getKey())) {
					continue;
				}
				ReportReference reference = PROBLEM_REPORT_REFERENCES.get(entry.getKey());
				if (reference == null) {
					resolved.put(entry.getKey(), entry.getValue());
					continue;
				}
				Object label = catalogs.getOrDefault(reference, Map.of()).get(entry.getValue());
				resolved.put(reference.header(), label == null ? "" : label);
			}
			return resolved;
		}).toList();
	}

	private Row getOrCreateRow(Sheet sheet, int rowNumber) {
		Row row = sheet.getRow(rowNumber);
		return row != null ? row : sheet.createRow(rowNumber);
	}

	private void clearRow(Row row) {
		for (int index = row.getFirstCellNum(); index < row.getLastCellNum(); index++) {
			Cell cell = row.getCell(index);
			if (cell != null) {
				cell.setBlank();
			}
		}
	}

	private void writeCell(Cell cell, Object value) {
		if (value instanceof Number number) {
			cell.setCellValue(number.doubleValue());
			return;
		}
		if (value instanceof Timestamp timestamp) {
			cell.setCellValue(timestamp.toLocalDateTime().toString());
			return;
		}
		cell.setCellValue(formatValue(value));
	}

	private void applyPayload(String tableName, Map<String, Object> payload, boolean deleteEnabled, String siteId, String inspectionId, TableMeta meta) {
		List<Map<String, Object>> rows = objectMapper.convertValue(payload.getOrDefault("rows", List.of()), new TypeReference<>() {});
		List<Map<String, Object>> deletedKeys = objectMapper.convertValue(payload.getOrDefault("deleted_keys", List.of()), new TypeReference<>() {});
		for (Map<String, Object> row : rows) {
			Map<String, Object> filtered = filterColumns(tableName, row, meta);
			Boolean exists = siteId == null ? null : validateRowSite(tableName, meta, filtered, siteId, inspectionId);
			upsertRow(tableName, meta, filtered, exists);
		}
		if (deleteEnabled) {
			for (Map<String, Object> deletedKey : deletedKeys) {
				if (siteId != null) validateRowSite(tableName, meta, filterColumns(tableName, deletedKey, meta), siteId, inspectionId);
                deleteRow(tableName, meta, deletedKey);
			}
		}
	}

	private void upsertRow(String tableName, TableMeta meta, Map<String, Object> filtered, Boolean knownExists) {
		if (filtered.isEmpty()) {
			return;
		}
		Map<String, Object> primaryKeyValues = primaryKeyValues(meta, filtered);
		if (primaryKeyValues.size() != meta.primaryKeys.size()) {
			throw new BusinessValidationException("Falta la llave primaria en una fila del paquete para " + tableName);
		}

		boolean exists = knownExists != null ? knownExists : existsByPrimaryKeys(tableName, meta.primaryKeys, primaryKeyValues);
		if (exists) {
			List<String> assignments = filtered.keySet().stream()
				.filter(column -> !meta.primaryKeys.contains(column))
				.map(column -> column + " = :" + column)
				.toList();
			if (assignments.isEmpty()) {
				return;
			}
			Map<String, Object> params = new HashMap<>(filtered);
			params.putAll(prefixPrimaryKeys(primaryKeyValues));
			String where = meta.primaryKeys.stream()
				.map(column -> column + " = :pk_" + column)
				.reduce((left, right) -> left + " AND " + right)
				.orElseThrow();
			jdbcClient.sql("UPDATE " + tableName + " SET " + String.join(", ", assignments) + " WHERE " + where)
				.params(params)
				.update();
			return;
		}

		String columns = String.join(", ", filtered.keySet());
		String placeholders = filtered.keySet().stream().map(column -> ":" + column).reduce((left, right) -> left + ", " + right).orElse("");
		jdbcClient.sql("INSERT INTO " + tableName + " (" + columns + ") VALUES (" + placeholders + ")")
			.params(filtered)
			.update();
	}

	private void deleteRow(String tableName, TableMeta meta, Map<String, Object> deletedKey) {
		Map<String, Object> primaryKeyValues = primaryKeyValues(meta, deletedKey);
		if (primaryKeyValues.size() != meta.primaryKeys.size()) {
			return;
		}
		Map<String, Object> params = prefixPrimaryKeys(primaryKeyValues);
		String where = meta.primaryKeys.stream()
			.map(column -> column + " = :pk_" + column)
			.reduce((left, right) -> left + " AND " + right)
			.orElseThrow();
		if (meta.columns.contains("Estatus")) {
			params.put("status", "Inactivo");
			params.put("now", Timestamp.valueOf(LocalDateTime.now()));
			StringBuilder sql = new StringBuilder("UPDATE " + tableName + " SET Estatus = :status");
			if (meta.columns.contains("Fecha_Mod")) {
				sql.append(", Fecha_Mod = :now");
			}
			jdbcClient.sql(sql + " WHERE " + where).params(params).update();
			return;
		}
		jdbcClient.sql("DELETE FROM " + tableName + " WHERE " + where).params(params).update();
	}

	private boolean existsByPrimaryKeys(String tableName, List<String> primaryKeys, Map<String, Object> values) {
		Map<String, Object> params = prefixPrimaryKeys(values);
		String where = primaryKeys.stream()
			.map(column -> column + " = :pk_" + column)
			.reduce((left, right) -> left + " AND " + right)
			.orElseThrow();
		Integer count = jdbcClient.sql("SELECT COUNT(*) FROM " + tableName + " WHERE " + where)
			.params(params)
			.query(Integer.class)
			.single();
		return count != null && count > 0;
	}

	private Map<String, Object> filterColumns(String tableName, Map<String, Object> payload, TableMeta meta) {
		Map<String, Object> filtered = new LinkedHashMap<>();
		List<String> unsupported = new ArrayList<>();
		boolean rejectUnsupported = ALLOWED_IMPORT_PATHS.stream().anyMatch(path -> path.endsWith("/" + tableName + ".json"));
		for (Map.Entry<String, Object> entry : payload.entrySet()) {
			String column = meta.canonicalColumns.get(entry.getKey().toLowerCase(Locale.ROOT));
			if (column != null) {
				if (meta.temporalColumns.contains(column) && entry.getValue() instanceof String text && text.isBlank()) {
                    throw new BusinessValidationException(tableName + "." + column
                        + " no admite texto vacío como fecha/hora; no se convertirá silenciosamente a NULL");
                }
                Object value = meta.temporalColumns.contains(column)
					? DateValueNormalizer.normalizeDatabaseDateValue(entry.getValue())
					: entry.getValue();
				filtered.put(column, value);
			} else if (rejectUnsupported) {
				unsupported.add(entry.getKey());
			}
		}
		if (!unsupported.isEmpty()) {
			throw new BusinessValidationException(tableName + " contiene columnas de Android no soportadas por MySQL: " + String.join(", ", unsupported));
		}
		return filtered;
	}
    private boolean validateRowSite(String table, TableMeta meta, Map<String, Object> filtered, String siteId, String inspectionId) {
        Map<String, Object> keys = primaryKeyValues(meta, filtered);
        if (meta.primaryKeys.isEmpty() || keys.size() != meta.primaryKeys.size() || keys.containsValue(null)) {
            throw new BusinessValidationException("Falta la llave primaria en una fila del paquete para " + table);
        }
        String where = meta.primaryKeys.stream().map(key -> key + " = ?")
            .collect(java.util.stream.Collectors.joining(" AND "));
        Map<String, Object> existing = singleRow("SELECT * FROM " + table + " WHERE " + where, keys.values().toArray());
        if (existing != null) validateRowOwnership(table, existing, siteId, inspectionId);
        Map<String, Object> merged = new LinkedHashMap<>();
        if (existing != null) merged.putAll(existing);
        merged.putAll(filtered);
        validateRowOwnership(table, merged, siteId, inspectionId);
		return existing != null;
    }

    private void validateRowOwnership(String table, Map<String, Object> row, String siteId, String inspectionId) {
        String rowSite = asString(row.get("Id_Sitio"));
        String rowInspection = asString(row.get("Id_Inspeccion"));
        if ("datos_reporte".equals(table) && !inspectionId.equalsIgnoreCase(rowInspection)) {
            throw new BusinessValidationException("datos_reporte pertenece a otra inspección o no identifica su inspección");
        }
        if ("historial_problemas".equals(table)) {
            Map<String, Object> problem = singleRow("SELECT Id_Sitio FROM problemas WHERE Id_Problema = ?", row.get("Id_Problema"));
            rowSite = problem == null ? null : asString(problem.get("Id_Sitio"));
        }
        if (rowInspection != null && !"inspecciones".equals(table)) {
            Map<String, Object> inspection = singleRow("SELECT Id_Sitio FROM inspecciones WHERE Id_Inspeccion = ?", rowInspection);
            String linkedSite = inspection == null ? null : asString(inspection.get("Id_Sitio"));
            if (!siteId.equalsIgnoreCase(linkedSite)) {
                throw new BusinessValidationException("La fila de " + table + " referencia una inspección ajena al sitio");
            }
            if (rowSite == null) rowSite = linkedSite;
        }
        if (!siteId.equalsIgnoreCase(rowSite)) {
            throw new BusinessValidationException("La fila de " + table + " no pertenece al sitio de la inspección");
        }
    }

	private void validateInspectionIdentity(Map<String, Object> manifest, String expectedInspectionId) {
		if (expectedInspectionId == null || expectedInspectionId.isBlank()) {
			throw new BusinessValidationException("No se indicó la inspección que se desea actualizar");
		}

		Map<String, Object> inspection = objectMapper.convertValue(
			manifest.getOrDefault("inspection", Map.of()),
			new TypeReference<>() {}
		);
		String packageInspectionId = firstNonBlank(
			asString(inspection.get("id_inspeccion")),
			asString(inspection.get("inspection_id")),
			asString(inspection.get("inspectionId")),
			asString(inspection.get("Id_Inspeccion"))
		);
		if (packageInspectionId == null) {
			throw new BusinessValidationException("El manifest no identifica la inspección contenida en el paquete");
		}
		if (!expectedInspectionId.equalsIgnoreCase(packageInspectionId)) {
			throw new BusinessValidationException("El paquete pertenece a otra inspección y no puede utilizarse para esta actualización");
		}

		Integer count = jdbcTemplate.queryForObject(
			"SELECT COUNT(*) FROM inspecciones WHERE Id_Inspeccion = ?",
			Integer.class,
			expectedInspectionId
		);
		if (count == null || count == 0) {
			throw new ResourceNotFoundException("No se encontró la inspección seleccionada para actualizar");
		}
	}

	private String firstNonBlank(String... values) {
		for (String value : values) {
			if (value != null && !value.isBlank()) {
				return value;
			}
		}
		return null;
	}

	private Map<String, Object> primaryKeyValues(TableMeta meta, Map<String, Object> row) {
		Map<String, Object> values = new LinkedHashMap<>();
		for (String primaryKey : meta.primaryKeys) {
			if (row.containsKey(primaryKey)) {
				values.put(primaryKey, row.get(primaryKey));
			}
		}
		return values;
	}

	private Map<String, Object> prefixPrimaryKeys(Map<String, Object> values) {
		Map<String, Object> params = new LinkedHashMap<>();
		values.forEach((key, value) -> params.put("pk_" + key, value));
		return params;
	}

	private TableMeta tableMeta(String tableName) {
		List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
			SELECT column_name AS Field, column_type AS Type, column_key AS `Key`
			FROM information_schema.columns
			WHERE table_schema = DATABASE() AND table_name = ?
			ORDER BY ordinal_position
			""", tableName);
		if (rows.isEmpty()) {
			throw new BusinessValidationException("La tabla " + tableName + " no existe en el backend actual");
		}
		List<String> columns = new ArrayList<>();
		Set<String> temporalColumns = new LinkedHashSet<>();
		List<String> primaryKeys = new ArrayList<>();
		Map<String, String> canonicalColumns = new HashMap<>();
		for (Map<String, Object> row : rows) {
			String field = Objects.toString(row.get("Field"), "");
			if (!field.isBlank()) {
				columns.add(field);
				canonicalColumns.put(field.toLowerCase(Locale.ROOT), field);
			}
			String type = Objects.toString(row.get("Type"), "").toLowerCase(Locale.ROOT);
			if (type.contains("date") || type.contains("time")) {
				temporalColumns.add(field);
			}
			if ("PRI".equals(Objects.toString(row.get("Key"), ""))) {
				primaryKeys.add(field);
			}
		}
		return new TableMeta(columns, temporalColumns, primaryKeys, canonicalColumns);
	}

	private Map<String, byte[]> readZipEntries(MultipartFile file) {
		Map<String, byte[]> entries = new LinkedHashMap<>();
		try (InputStream inputStream = file.getInputStream(); ZipInputStream zipInputStream = new ZipInputStream(inputStream)) {
			ZipEntry zipEntry;
			while ((zipEntry = zipInputStream.getNextEntry()) != null) {
				if (!zipEntry.isDirectory()) {
					entries.put(zipEntry.getName(), zipInputStream.readAllBytes());
				}
			}
			return entries;
		} catch (IOException exception) {
			throw new BusinessValidationException("No fue posible leer el paquete ZIP seleccionado");
		}
	}

	@SuppressWarnings("unchecked")
	private <T> T parseJsonRequired(Map<String, byte[]> entries, String path) {
		byte[] content = entries.get(path);
		if (content == null) {
			throw new BusinessValidationException("No se encontró el archivo " + path + " dentro del paquete");
		}
		try {
			return (T) objectMapper.readValue(content, Object.class);
		} catch (IOException exception) {
			throw new BusinessValidationException("El archivo " + path + " no contiene JSON válido");
		}
	}

	private void validateChecksums(Map<String, byte[]> entries, Map<String, String> checksums, List<String> filesInManifest) {
		for (String path : filesInManifest) {
			byte[] content = entries.get(path);
			if (content == null) {
				throw new BusinessValidationException("El paquete no contiene el archivo " + path);
			}
			String expected = checksums.get(path);
			String actual = "sha256:" + sha256(content);
			if (!actual.equals(expected)) {
				throw new BusinessValidationException("El checksum no coincide para " + path);
			}
		}
		byte[] manifest = entries.get("manifest.json");
		if (manifest == null || !("sha256:" + sha256(manifest)).equals(checksums.get("manifest.json"))) {
			throw new BusinessValidationException("El checksum del manifest no coincide");
		}
	}

	private boolean isAllowedImportPath(String path, List<String> configuredGlobalTables) {
		return ALLOWED_IMPORT_PATHS.contains(path)
			|| "globals/export_table_scope.json".equals(path)
			|| isTemplatePath(path)
			|| (!"globals/usuarios.json".equalsIgnoreCase(path)
				&& configuredGlobalTables.stream().anyMatch(table -> ("globals/" + table + ".json").equals(path)));
	}

	private boolean isDeleteEnabled(String path, List<String> configuredGlobalTables) {
		return DELETE_ENABLED_PATHS.contains(path)
			|| (!"globals/usuarios.json".equalsIgnoreCase(path)
				&& configuredGlobalTables.stream().anyMatch(table -> ("globals/" + table + ".json").equals(path)));
	}

	private boolean isTemplatePath(String path) {
		return path.startsWith("templates/") && !path.contains("..");
	}

	private List<String> configuredGlobalExportTables() {
		if (!tableExists("export_table_scope")) {
			throw new BusinessValidationException("La tabla export_table_scope es obligatoria para exportar catálogos globales");
		}

		List<Map<String, Object>> rows = jdbcTemplate.queryForList(
			"SELECT table_name FROM export_table_scope WHERE enabled = 1 AND scope = 'GLOBAL' ORDER BY table_name"
		);
		List<String> tableNames = new ArrayList<>();
		for (Map<String, Object> row : rows) {
			String tableName = Objects.toString(row.get("table_name"), "").trim();
			if (!tableName.matches("[A-Za-z0-9_]+")) {
				throw new BusinessValidationException("Nombre de tabla no válido en export_table_scope: " + tableName);
			}
			if (!tableName.isBlank() && !"usuarios".equalsIgnoreCase(tableName)) {
				tableNames.add(tableName);
			}
		}
		if (tableNames.isEmpty()) {
			throw new BusinessValidationException("No hay tablas globales habilitadas en export_table_scope");
		}
		return tableNames;
	}


	private Map<String, Object> payload(String table, String scope, Map<String, Object> filters, List<Map<String, Object>> rows) {
		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("table", table);
		payload.put("scope", scope);
		payload.put("filters", normalizeExportRow(filters));
		payload.put("row_count", rows.size());
		payload.put("rows", rows);
		return payload;
	}

	private void normalizeExportRows(List<Map<String, Object>> rows) {
		rows.forEach(row -> row.replaceAll((column, value) ->
			isIdentifierColumn(column) && value instanceof String text ? text.toUpperCase(Locale.ROOT) : value));
	}

	private Map<String,Object> normalizeExportRow(Map<String,Object> source){
		Map<String,Object> normalized=new LinkedHashMap<>();
		source.forEach((column,value)->normalized.put(column,isIdentifierColumn(column)&&value instanceof String text?text.toUpperCase(Locale.ROOT):value));
		return normalized;
	}

	private boolean isIdentifierColumn(String column){
		String name=column.toLowerCase(Locale.ROOT);
		return name.equals("id")||name.startsWith("id_")||name.endsWith("id")||name.equals("creado_por")||name.equals("modificado_por")||name.equals("revisado_por");
	}

	private Map<String, Object> payload(
		String table,
		String scope,
		Map<String, Object> filters,
		List<Map<String, Object>> rows,
		List<Map<String, Object>> deletedKeys
	) {
		return payload(table, scope, filters, rows);
	}

	private Map<String, Object> singleRow(String sql, Object... args) {
		List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql, args);
		return rows.isEmpty() ? null : rows.getFirst();
	}

	private Map<String,Object> exportSingleRow(String tableName,String where,Object... args){
		List<Map<String,Object>> rows=exportRows(tableName,where,args);
		return rows.isEmpty()?null:rows.getFirst();
	}

	private List<Map<String,Object>> exportRows(String tableName,String where,Object... args){
		TableMeta meta=tableMeta(tableName);
		Set<String> temporalColumns=new LinkedHashSet<>(meta.temporalColumns());
		String columns=meta.columns().stream().map(column->{
			String identifier=quoteIdentifier(column);
			if(!temporalColumns.contains(column))return identifier;
			return "CASE WHEN CAST("+identifier+" AS CHAR) LIKE '0000-00-00%' THEN NULL ELSE CAST("+identifier+" AS CHAR) END AS "+identifier;
		}).collect(java.util.stream.Collectors.joining(", "));
		String sql="SELECT "+columns+" FROM "+quoteIdentifier(tableName)+(where==null||where.isBlank()?"":" WHERE "+where);
		List<Map<String,Object>> rows=jdbcTemplate.queryForList(sql,args);
		normalizeExportRows(rows);
		return rows;
	}

	private String quoteIdentifier(String identifier){
		return "`"+identifier.replace("`","``")+"`";
	}

	private boolean tableExists(String tableName) {
		Integer count = jdbcTemplate.queryForObject(
			"SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE() AND table_name = ?",
			Integer.class,
			tableName
		);
		return count != null && count > 0;
	}

	private void writeZipEntry(ZipOutputStream zipOutputStream, String path, byte[] content) throws IOException {
		zipOutputStream.putNextEntry(new ZipEntry(path));
		zipOutputStream.write(content);
		zipOutputStream.closeEntry();
	}

	private byte[] jsonBytes(Object value) {
		try {
			return objectMapper.writerWithDefaultPrettyPrinter().writeValueAsBytes(value);
		} catch (IOException exception) {
			throw new BusinessValidationException("No fue posible serializar el paquete de inspección");
		}
	}

	private String sha256(byte[] bytes) {
		try {
			MessageDigest digest = MessageDigest.getInstance("SHA-256");
			byte[] hash = digest.digest(bytes);
			StringBuilder builder = new StringBuilder();
			for (byte value : hash) {
				builder.append(String.format("%02x", value));
			}
			return builder.toString();
		} catch (NoSuchAlgorithmException exception) {
			throw new IllegalStateException(exception);
		}
	}

	private void ensureExportsDirectory() {
		try {
			Files.createDirectories(exportsDirectory);
		} catch (IOException exception) {
			throw new BusinessValidationException("No fue posible preparar el directorio de exportaciones");
		}
	}

	private void validateInsideExports(Path file) {
		if (!file.toAbsolutePath().normalize().startsWith(exportsDirectory)) {
			throw new BusinessValidationException("La ruta del archivo de exportación no es válida");
		}
	}

	private String sanitizeExportFileName(String fileName) {
		String safeName = Path.of(Objects.requireNonNullElse(fileName, "inspeccion.zip")).getFileName().toString()
			.replaceAll("[\\\\/:*?\"<>|]", "_")
			.trim();
		if (safeName.isBlank()) {
			safeName = "inspeccion.zip";
		}
		if (!safeName.toLowerCase(Locale.ROOT).endsWith(".zip")) {
			safeName += ".zip";
		}
		return safeName;
	}

	private String sanitizeFragment(String value) {
		if (value == null || value.isBlank()) {
			return "SIN_DATO";
		}
		return value.replaceAll("[^A-Za-z0-9_-]", "_");
	}

	private String extension(String fileName) {
		int dot = fileName.lastIndexOf('.');
		return dot < 0 ? "" : fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
	}

	private String asString(Object value) {
		return value == null ? null : value.toString();
	}

	private String formatValue(Object value) {
		if (value instanceof Timestamp timestamp) {
			return timestamp.toLocalDateTime().toString();
		}
		if (value instanceof byte[] bytes) {
			return Base64.getEncoder().encodeToString(bytes);
		}
		return Objects.toString(value, "");
	}

	private record TableMeta(List<String> columns, Set<String> temporalColumns, List<String> primaryKeys, Map<String, String> canonicalColumns) {
	}

	private record ReportReference(String header, String table, String idColumn, String labelColumn) {
	}

	public record ExportedInspectionPackage(String fileName, String absolutePath) {
	}

	public record ImportInspectionResult(int processedFiles, List<String> paths) {
	}
	public enum PackageTarget { ANDROID, ADMINISTRATIVE }
}
