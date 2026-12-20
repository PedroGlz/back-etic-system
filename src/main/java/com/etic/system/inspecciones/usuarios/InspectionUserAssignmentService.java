package com.etic.system.inspecciones.usuarios;
import com.etic.system.shared.domain.exception.BusinessValidationException;import com.etic.system.userdirectory.application.UserDirectoryPort;import java.util.*;import org.springframework.stereotype.Service;
@Service public class InspectionUserAssignmentService {
    private final InspectionUserAssignmentRepository repository;private final UserDirectoryPort directory;public InspectionUserAssignmentService(InspectionUserAssignmentRepository repository,UserDirectoryPort directory){this.repository=repository;this.directory=directory;}
    public List<String> validate(List<String> requested){if(requested==null)return null;List<String> ids=requested.stream().filter(Objects::nonNull).map(String::trim).filter(value->!value.isEmpty()).distinct().toList();if(ids.isEmpty())return List.of();var profiles=directory.findProfiles(ids);if(ids.stream().anyMatch(id->{var p=profiles.get(id.toLowerCase(Locale.ROOT));return p==null||!p.assignable();}))throw new BusinessValidationException("Uno o más usuarios no están activos o no tienen acceso a ETIC PDM");return ids;}
    public void synchronize(String inspection,List<String> users,String actor){if(users!=null)repository.synchronize(inspection,users,actor);}public Map<String,List<String>> findIds(Collection<String> inspections){return repository.findByInspectionIds(inspections);}
}
