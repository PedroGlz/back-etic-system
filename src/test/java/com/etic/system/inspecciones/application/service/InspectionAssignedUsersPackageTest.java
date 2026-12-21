package com.etic.system.inspecciones.application.service;

import com.etic.system.config.StorageProperties;
import com.etic.system.inspecciones.usuarios.InspectionUserAssignmentRepository;
import com.etic.system.userdirectory.application.UserDirectoryPort;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class InspectionAssignedUsersPackageTest {
    @Test
    void usesExistingInspectionDirectoryForAssignedUsersPayload() {
        assertEquals(
            "inspection/inspeccion_usuarios.json",
            ReflectionTestUtils.getField(InspectionPackageService.class,"ASSIGNED_USERS_PATH"));
    }

    @Test
    void createsAdministrativeRowsWithBatchResolvedNames() {
        JdbcTemplate jdbc=mock(JdbcTemplate.class);
        var repository=mock(InspectionUserAssignmentRepository.class);
        var directory=mock(UserDirectoryPort.class);
        when(jdbc.queryForList("SELECT Id_Inspeccion FROM inspecciones WHERE Id_Sitio = ?",String.class,"site"))
            .thenReturn(List.of("inspection-1"));
        when(repository.findAssignmentsByInspectionIds(List.of("inspection-1"))).thenReturn(List.of(
            new InspectionUserAssignmentRepository.UserAssignment("inspection-1","user-1","MANUAL"),
            new InspectionUserAssignmentRepository.UserAssignment("inspection-1","user-2","LEGACY")));
        when(directory.findProfiles(List.of("user-1","user-2"))).thenReturn(Map.of(
            "user-1",new UserDirectoryPort.UserProfile("user-1","Ana Pérez","ana",true,"ACTIVE",true),
            "user-2",new UserDirectoryPort.UserProfile("user-2","Luis Díaz","luis",false,"INACTIVE",false)));
        var service=new InspectionPackageService(jdbc,null,new ObjectMapper(),null,new StorageProperties(),repository,directory);

        Map<String,Object> payload=ReflectionTestUtils.invokeMethod(service,"assignedUsersPayload","site");
        List<Map<String,Object>> rows=(List<Map<String,Object>>)payload.get("rows");

        assertEquals(2,rows.size());
        assertEquals(List.of("Ana Pérez","Luis Díaz"),rows.stream().map(row->row.get("Nombre_Completo")).toList());
        assertEquals(List.of("MANUAL","LEGACY"),rows.stream().map(row->row.get("Origen")).toList());
        verify(directory).findProfiles(List.of("user-1","user-2"));
    }
}
