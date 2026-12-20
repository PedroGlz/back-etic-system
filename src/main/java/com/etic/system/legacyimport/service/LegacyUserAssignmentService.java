package com.etic.system.legacyimport.service;

import com.etic.system.inspecciones.usuarios.InspectionUserAssignmentRepository;
import com.etic.system.legacyimport.parser.LegacyDatasetStore;
import com.etic.system.legacyimport.report.LegacyEtlReportBuilder;
import com.etic.system.userdirectory.application.UserDirectoryPort;
import com.etic.system.userdirectory.application.UserDirectoryUnavailableException;
import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
public class LegacyUserAssignmentService {
    private static final int BATCH_SIZE = 500;
    private final LegacyDatasetStore datasets;
    private final UserDirectoryPort directory;
    private final InspectionUserAssignmentRepository assignments;

    public LegacyUserAssignmentService(LegacyDatasetStore datasets, UserDirectoryPort directory,
        InspectionUserAssignmentRepository assignments) {
        this.datasets = datasets;
        this.directory = directory;
        this.assignments = assignments;
    }

    public void importAssignments(Path staged, String createdBy, LegacyEtlReportBuilder report) {
        Set<String> knownUsers = new LinkedHashSet<>();
        Path users = datasets.datasetPath(staged, "ccUsers");
        if (Files.isRegularFile(users)) datasets.forEach(staged, "ccUsers", row -> add(knownUsers, row.get("SYSUserID")));

        Map<String, Set<String>> inspectionsByHistoricalUser = new LinkedHashMap<>();
        datasets.forEach(staged, "inspectionDetails", row -> {
            String inspection = text(row.get("InspectionID"));
            String historicalUser = text(row.get("TechSYSUserID"));
            if (inspection == null || historicalUser == null) return;
            if (!knownUsers.isEmpty() && !knownUsers.contains(historicalUser)) {
                report.warning("inspeccion_usuarios", "Usuario legacy " + historicalUser + " no existe en ccUsers; asignación omitida para inspección " + inspection);
                return;
            }
            inspectionsByHistoricalUser.computeIfAbsent(historicalUser, ignored -> new LinkedHashSet<>()).add(inspection);
        });
        if (inspectionsByHistoricalUser.isEmpty()) return;

        Map<String, Set<String>> resolvedAssignments = new LinkedHashMap<>();
        List<String> identifiers = new ArrayList<>(inspectionsByHistoricalUser.keySet());
        try {
            for (int start = 0; start < identifiers.size(); start += BATCH_SIZE) {
                List<String> block = identifiers.subList(start, Math.min(start + BATCH_SIZE, identifiers.size()));
                Map<String, UserDirectoryPort.HistoricalResolution> resolutions = directory.resolveHistorical(block);
                for (String identifier : block) {
                    UserDirectoryPort.HistoricalResolution resolution = resolutions.get(identifier);
                    if (resolution != null && "RESOLVED".equals(resolution.status()) && text(resolution.idUser()) != null) {
                        for (String inspection : inspectionsByHistoricalUser.get(identifier))
                            resolvedAssignments.computeIfAbsent(inspection, ignored -> new LinkedHashSet<>()).add(resolution.idUser());
                    } else {
                        String status = resolution == null ? "NOT_FOUND" : resolution.status();
                        report.warning("inspeccion_usuarios", "Usuario legacy " + identifier + " no asignado: " + status);
                    }
                }
            }
        } catch (UserDirectoryUnavailableException exception) {
            report.warning("inspeccion_usuarios", "No fue posible resolver usuarios legacy en License Control; la importación continúa sin asignaciones");
            return;
        }
        assignments.insertLegacy(resolvedAssignments, createdBy);
    }

    private void add(Set<String> values, Object value) { String text = text(value); if (text != null) values.add(text); }
    private String text(Object value) { return value == null || value.toString().isBlank() ? null : value.toString().trim(); }
}
