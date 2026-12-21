package com.etic.system.inspecciones.application.service;

import com.etic.system.config.StorageProperties;
import com.etic.system.inspecciones.usuarios.InspectionUserAssignmentRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;

import java.io.ByteArrayOutputStream;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class InspectionAdministrativePackageTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void importsAndReimportsAssignmentsWithoutDeletingOrReplacingExistingRows() throws Exception {
        JdbcTemplate jdbc=mock(JdbcTemplate.class);
        when(jdbc.queryForList("SELECT Id_Sitio FROM inspecciones WHERE Id_Inspeccion = ?","inspection"))
            .thenReturn(List.of(Map.of("Id_Sitio","site")));
        when(jdbc.queryForObject("SELECT COUNT(*) FROM inspecciones WHERE Id_Inspeccion = ?",Integer.class,"inspection")).thenReturn(1);
        when(jdbc.queryForObject(anyString(),eq(Integer.class),eq("export_table_scope"))).thenReturn(1);
        when(jdbc.queryForList("SELECT table_name FROM export_table_scope WHERE enabled = 1 AND scope = 'GLOBAL' ORDER BY table_name")).thenReturn(List.of(Map.of("table_name","catalogo")));
        InspectionUserAssignmentRepository assignments=mock(InspectionUserAssignmentRepository.class);
        InspectionPackageService service=new InspectionPackageService(jdbc,null,mapper,null,new StorageProperties(),assignments);
        MockMultipartFile zip=administrativeZip();

        service.importInspectionResult("inspection",zip,"actor");
        service.importInspectionResult("inspection",zip,"actor");

        verify(assignments,times(2)).insertImported(eq("inspection"),argThat(values -> values.size()==2),eq("actor"));
        verify(assignments,never()).synchronize(anyString(),anyList(),anyString());
    }

    private MockMultipartFile administrativeZip() throws Exception {
        String path="administrative/inspeccion_usuarios.json";
        Map<String,Object> payload=Map.of("table","inspeccion_usuarios","rows",List.of(
            Map.of("Id_Inspeccion","source","Id_User","user-1","Origen","MANUAL"),
            Map.of("Id_Inspeccion","source","Id_User","user-2","Origen","LEGACY"),
            Map.of("Id_Inspeccion","source","Id_User","user-1","Origen","MANUAL")));
        Map<String,byte[]> entries=new LinkedHashMap<>();entries.put(path,mapper.writeValueAsBytes(payload));
        byte[] manifest=mapper.writeValueAsBytes(Map.of("package_type","inspection_administrative","format_version",1,"schema_version",3,"inspection",Map.of("id_inspeccion","inspection"),"files",List.of(path)));
        entries.put("manifest.json",manifest);
        Map<String,String> checksums=new LinkedHashMap<>();entries.forEach((name,bytes)->checksums.put(name,"sha256:"+HexFormat.of().formatHex(digest(bytes))));entries.put("checksums.json",mapper.writeValueAsBytes(checksums));
        ByteArrayOutputStream output=new ByteArrayOutputStream();try(ZipOutputStream zip=new ZipOutputStream(output)){for(var entry:entries.entrySet()){zip.putNextEntry(new ZipEntry(entry.getKey()));zip.write(entry.getValue());zip.closeEntry();}}
        return new MockMultipartFile("bd_inspeccion","admin.zip","application/zip",output.toByteArray());
    }
    private byte[] digest(byte[] value){try{return MessageDigest.getInstance("SHA-256").digest(value);}catch(Exception exception){throw new IllegalStateException(exception);}}
}
