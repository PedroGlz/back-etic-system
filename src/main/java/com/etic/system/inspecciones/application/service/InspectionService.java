package com.etic.system.inspecciones.application.service;

import com.etic.system.inspecciones.application.command.UpdateInspectionStatusCommand;
import com.etic.system.inspecciones.application.command.UpsertInspectionCommand;
import com.etic.system.inspecciones.application.port.out.InspectionPersistencePort;
import com.etic.system.inspecciones.domain.model.InspectionLocation;
import com.etic.system.inspecciones.domain.model.InspectionSession;
import com.etic.system.inspecciones.domain.model.InspectionStatusIds;
import com.etic.system.inspecciones.domain.model.InspectionSummary;
import com.etic.system.inspecciones.domain.model.AssignedInspectionUser;
import com.etic.system.inspecciones.usuarios.InspectionUserAssignmentService;
import com.etic.system.userdirectory.application.UserDirectoryPort;
import com.etic.system.shared.domain.exception.BusinessValidationException;
import com.etic.system.shared.domain.exception.ResourceNotFoundException;
import jakarta.servlet.http.HttpSession;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Service
public class InspectionService {

	private static final String SESSION_KEY = "selectedInspection";

	private final InspectionPersistencePort persistencePort;
	private final InspectionUserAssignmentService assignments;
	private final UserDirectoryPort userDirectory;

	public InspectionService(InspectionPersistencePort persistencePort,InspectionUserAssignmentService assignments,UserDirectoryPort userDirectory) {
		this.persistencePort = persistencePort;
		this.assignments=assignments;this.userDirectory=userDirectory;
	}

	public List<InspectionSummary> findAll() {
		return enrich(persistencePort.findAll());
	}

	public InspectionSummary findById(String inspectionId) {
		return enrich(persistencePort.findById(inspectionId).stream().toList()).stream().findFirst()
			.orElseThrow(() -> new ResourceNotFoundException("No se encontró la inspección solicitada"));
	}

	public Optional<InspectionSummary> findPreviousBySite(String siteId) {
		return persistencePort.findPreviousBySite(siteId);
	}

	public InspectionSession currentSelection(HttpSession session) {
		Object selected = session.getAttribute(SESSION_KEY);
		if (selected instanceof InspectionSession inspectionSession) {
			return inspectionSession;
		}
		throw new ResourceNotFoundException("No hay una inspección abierta en la sesión actual");
	}

	public void clearSelection(HttpSession session) {
		session.removeAttribute(SESSION_KEY);
		session.removeAttribute("inspeccion");
		session.removeAttribute("nombreSitio");
		session.removeAttribute("Id_Inspeccion");
		session.removeAttribute("Id_Status_Inspeccion");
		session.removeAttribute("Id_Sitio");
	}

	@Transactional
	public InspectionSummary create(UpsertInspectionCommand command, String userId) {
		validateRequiredFields(command, false);
		List<String> assignedUsers=assignments.validate(command.assignedUserIds());

		String statusId = normalizeStatus(command.statusId());
		if (InspectionStatusIds.IN_PROGRESS.equals(statusId)
			&& persistencePort.hasOpenInspectionOnSite(command.siteId(), null)) {
			throw new BusinessValidationException("Ya existe una inspección en progreso para el sitio seleccionado");
		}

		List<InspectionLocation> locations = persistencePort.findActiveLocationsBySite(command.siteId());

		Integer maxInspectionNumber = persistencePort.findMaxInspectionNumber();
		int nextInspectionNumber = maxInspectionNumber == null ? 1 : maxInspectionNumber + 1;
		Integer previousInspectionNumber = persistencePort.findMaxInspectionNumberBySite(command.siteId());
		int daysCount = calculateDays(command.startDate(), command.endDate());
		String photosRoute = "public/Archivos_ETIC/inspecciones/" + nextInspectionNumber;

		String inspectionId = persistencePort.createInspection(
			command,
			statusId,
			nextInspectionNumber,
			previousInspectionNumber,
			daysCount,
			photosRoute,
			userId
		);
		if (!locations.isEmpty()) {
			persistencePort.createInspectionDetails(inspectionId, command.siteId(), locations, userId);
		}
		assignments.synchronize(inspectionId,assignedUsers,userId);

		return findById(inspectionId);
	}

	@Transactional
	public InspectionSummary update(String inspectionId, UpsertInspectionCommand command, String userId) {
		InspectionSummary current = findById(inspectionId);
		validateRequiredFields(command, true);
		List<String> assignedUsers=assignments.validate(command.assignedUserIds());

		if (!current.latestForSite() || InspectionStatusIds.CLOSED.equals(current.statusId())) {
			throw new BusinessValidationException("Solo la inspección más reciente y no cerrada puede editarse");
		}

		if (!persistencePort.isValidSiteHierarchy(command.clientId(), command.siteGroupId(), command.siteId())) {
			throw new BusinessValidationException("El cliente, grupo de sitios y sitio seleccionados no tienen una relación válida");
		}

		String statusId = normalizeStatus(command.statusId());
		if (InspectionStatusIds.IN_PROGRESS.equals(statusId)
			&& persistencePort.hasOpenInspectionOnSite(command.siteId(), inspectionId)) {
			throw new BusinessValidationException("Ya existe otra inspección en progreso para el sitio seleccionado");
		}

		int daysCount = calculateDays(command.startDate(), command.endDate());
		persistencePort.updateInspection(inspectionId, command, statusId, daysCount, userId);
		if (!current.siteId().equals(command.siteId())) {
			persistencePort.updateInspectionRelationsSite(inspectionId, current.siteId(), command.siteId());
		}
		assignments.synchronize(inspectionId,assignedUsers,userId);
		return findById(inspectionId);
	}

	private List<InspectionSummary> enrich(List<InspectionSummary> summaries){
		if(summaries.isEmpty())return summaries;var byInspection=assignments.findIds(summaries.stream().map(InspectionSummary::id).toList());List<String> ids=byInspection.values().stream().flatMap(List::stream).distinct().toList();
		if(ids.isEmpty())return summaries;var profiles=userDirectory.findProfiles(ids);return summaries.stream().map(summary->{List<AssignedInspectionUser> users=byInspection.getOrDefault(summary.id(),List.of()).stream().map(id->{var profile=profiles.get(id.toLowerCase(java.util.Locale.ROOT));return profile==null?new AssignedInspectionUser(id,null,null,false):new AssignedInspectionUser(id,profile.fullName(),profile.username(),profile.active());}).toList();return copy(summary,users);}).toList();
	}
	private InspectionSummary copy(InspectionSummary s,List<AssignedInspectionUser> users){return new InspectionSummary(s.id(),s.inspectionNumber(),s.previousInspectionNumber(),s.clientId(),s.clientName(),s.siteGroupId(),s.siteGroupName(),s.siteId(),s.siteName(),s.statusId(),s.statusName(),s.startDate(),s.endDate(),s.daysCount(),s.detailCount(),s.temperatureUnit(),s.photosRoute(),s.latestForSite(),s.editable(),s.deletable(),s.exportable(),s.uploadable(),s.openable(),users);}

	@Transactional
	public void deactivate(String inspectionId, String userId, HttpSession session) {
		InspectionSummary current = findById(inspectionId);
		if (!current.deletable()) {
			throw new BusinessValidationException("Solo la inspección más reciente y no cerrada puede eliminarse");
		}
		persistencePort.deactivateInspection(inspectionId, userId);

		Object selected = session.getAttribute(SESSION_KEY);
		if (selected instanceof InspectionSession inspectionSession && inspectionSession.id().equals(inspectionId)) {
			clearSelection(session);
		}
	}

	@Transactional
	public InspectionSummary updateStatus(
		String inspectionId,
		UpdateInspectionStatusCommand command,
		String userId,
		HttpSession session
	) {
		InspectionSummary current = findById(inspectionId);
		if (!current.latestForSite()) {
			throw new BusinessValidationException("Solo la inspección más reciente del sitio puede cambiar de estatus");
		}

		String statusId = normalizeStatus(command.statusId());
		LocalDateTime endDate = command.endDate();
		if (InspectionStatusIds.CLOSED.equals(statusId) && endDate == null) {
			endDate = LocalDateTime.now();
		}
		if (!InspectionStatusIds.CLOSED.equals(statusId)) {
			endDate = null;
		}

		int daysCount = calculateDays(current.startDate(), endDate);
		persistencePort.updateInspectionStatus(inspectionId, statusId, endDate, daysCount, userId);

		InspectionSummary updated = findById(inspectionId);
		Object selected = session.getAttribute(SESSION_KEY);
		if (selected instanceof InspectionSession inspectionSession && inspectionSession.id().equals(inspectionId)) {
			session.setAttribute(SESSION_KEY, toSession(updated));
			session.setAttribute("Id_Status_Inspeccion", updated.statusId());
		}
		return updated;
	}

	public InspectionSession open(String inspectionId, HttpSession session) {
		InspectionSession inspectionSession = persistencePort.findSessionById(inspectionId)
			.orElseThrow(() -> new ResourceNotFoundException("No se encontró la inspección solicitada"));
		session.setAttribute(SESSION_KEY, inspectionSession);
		session.setAttribute("inspeccion", inspectionSession.inspectionNumber());
		session.setAttribute("nombreSitio", inspectionSession.siteName());
		session.setAttribute("Id_Inspeccion", inspectionSession.id());
		session.setAttribute("Id_Status_Inspeccion", inspectionSession.statusId());
		session.setAttribute("Id_Sitio", inspectionSession.siteId());
		return inspectionSession;
	}

	private void validateRequiredFields(UpsertInspectionCommand command, boolean update) {
		if (isBlank(command.clientId())) {
			throw new BusinessValidationException("El cliente es obligatorio");
		}
		if (isBlank(command.siteGroupId())) {
			throw new BusinessValidationException("El grupo de sitios es obligatorio");
		}
		if (isBlank(command.siteId())) {
			throw new BusinessValidationException("El sitio es obligatorio");
		}
		if (command.startDate() != null && command.endDate() != null && command.endDate().isBefore(command.startDate())) {
			throw new BusinessValidationException("La fecha final no puede ser anterior a la fecha inicial");
		}
		if (!isBlank(command.temperatureUnit()) && !"C".equalsIgnoreCase(command.temperatureUnit()) && !"F".equalsIgnoreCase(command.temperatureUnit())) {
			throw new BusinessValidationException("La unidad de temperatura debe ser C o F");
		}
		if (!update && isBlank(command.statusId())) {
			return;
		}
		if (InspectionStatusIds.CLOSED.equals(normalizeStatus(command.statusId())) && command.endDate() == null) {
			throw new BusinessValidationException("La fecha final es obligatoria cuando la inspección se guarda como cerrada");
		}
	}

	private String normalizeStatus(String statusId) {
		return isBlank(statusId) ? InspectionStatusIds.IN_PROGRESS : statusId;
	}

	private int calculateDays(LocalDateTime startDate, LocalDateTime endDate) {
		if (startDate == null || endDate == null) {
			return 1;
		}
		return (int) Math.abs(Duration.between(startDate, endDate).toDays());
	}

	private InspectionSession toSession(InspectionSummary summary) {
		return new InspectionSession(
			summary.id(),
			summary.inspectionNumber(),
			summary.clientId(),
			summary.clientName(),
			summary.siteId(),
			summary.siteName(),
			summary.statusId(),
			summary.statusName()
		);
	}

	private boolean isBlank(String value) {
		return value == null || value.isBlank();
	}
}
