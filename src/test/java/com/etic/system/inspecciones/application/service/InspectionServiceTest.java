package com.etic.system.inspecciones.application.service;

import com.etic.system.inspecciones.application.command.UpsertInspectionCommand;
import com.etic.system.inspecciones.application.port.out.InspectionPersistencePort;
import com.etic.system.inspecciones.domain.model.InspectionLocation;
import com.etic.system.inspecciones.domain.model.InspectionSession;
import com.etic.system.inspecciones.domain.model.InspectionStatusIds;
import com.etic.system.inspecciones.domain.model.InspectionSummary;
import com.etic.system.inspecciones.usuarios.InspectionUserAssignmentService;
import com.etic.system.userdirectory.application.UserDirectoryPort;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;

class InspectionServiceTest {

	@Test
	void shouldAllowCreateWithNullStartDate() {
		StubInspectionPersistencePort persistencePort = new StubInspectionPersistencePort();
		InspectionService service = service(persistencePort);
		UpsertInspectionCommand command = new UpsertInspectionCommand(
			"client-1",
			"group-1",
			"site-1",
			null,
			"C",
			null,
			null,
			null
		);

		service.create(command, "user-1");

		assertNull(persistencePort.createdCommand.startDate());
		assertNull(persistencePort.createdCommand.endDate());
	}

	@Test
	void shouldAllowCreateWithValidStartDate() {
		StubInspectionPersistencePort persistencePort = new StubInspectionPersistencePort();
		InspectionService service = service(persistencePort);
		LocalDateTime startDate = LocalDateTime.of(2026, 6, 28, 10, 15);
		UpsertInspectionCommand command = new UpsertInspectionCommand(
			"client-1",
			"group-1",
			"site-1",
			null,
			"C",
			startDate,
			null,
			null
		);

		service.create(command, "user-1");

		assertEquals(startDate, persistencePort.createdCommand.startDate());
		assertNull(persistencePort.createdCommand.endDate());
	}

	@Test
	void shouldCreateWithoutDetailsWhenSiteHasNoActiveLocations() {
		StubInspectionPersistencePort persistencePort = new StubInspectionPersistencePort();
		persistencePort.activeLocations = List.of();
		InspectionService service = service(persistencePort);
		UpsertInspectionCommand command = new UpsertInspectionCommand(
			"client-1",
			"group-1",
			"site-1",
			null,
			"C",
			null,
			null,
			null
		);

		service.create(command, "user-1");

		assertEquals(command, persistencePort.createdCommand);
		assertEquals(0, persistencePort.createdDetailsCount);
	}

	@Test
	void shouldCreateDetailsWhenSiteHasActiveLocations() {
		StubInspectionPersistencePort persistencePort = new StubInspectionPersistencePort();
		InspectionService service = service(persistencePort);
		UpsertInspectionCommand command = new UpsertInspectionCommand(
			"client-1",
			"group-1",
			"site-1",
			null,
			"C",
			null,
			null,
			null
		);

		service.create(command, "user-1");

		assertEquals(1, persistencePort.createdDetailsCount);
	}

	@Test
	void shouldUseGlobalMaximumForNewNumberAndSiteMaximumForPreviousNumber() {
		StubInspectionPersistencePort persistencePort = new StubInspectionPersistencePort();
		persistencePort.maxInspectionNumber = 80;
		persistencePort.maxInspectionNumberBySite = 45;
		InspectionService service = service(persistencePort);

		service.create(commandForSite("site-1"), "user-1");

		assertEquals(81, persistencePort.createdInspectionNumber);
		assertEquals(45, persistencePort.createdPreviousInspectionNumber);
		assertEquals("site-1", persistencePort.requestedPreviousInspectionSiteId);
	}

	@Test
	void shouldKeepPreviousNumberNullWhenSiteHasNoInspectionHistory() {
		StubInspectionPersistencePort persistencePort = new StubInspectionPersistencePort();
		persistencePort.maxInspectionNumber = 80;
		persistencePort.maxInspectionNumberBySite = null;
		InspectionService service = service(persistencePort);

		service.create(commandForSite("site-without-history"), "user-1");

		assertEquals(81, persistencePort.createdInspectionNumber);
		assertNull(persistencePort.createdPreviousInspectionNumber);
		assertEquals("site-without-history", persistencePort.requestedPreviousInspectionSiteId);
	}

	private static UpsertInspectionCommand commandForSite(String siteId) {
		return new UpsertInspectionCommand("client-1", "group-1", siteId, null, "C", null, null, null);
	}

	private static InspectionService service(InspectionPersistencePort persistence) {
		return new InspectionService(persistence, mock(InspectionUserAssignmentService.class), mock(UserDirectoryPort.class));
	}

	private static final class StubInspectionPersistencePort implements InspectionPersistencePort {

		private UpsertInspectionCommand createdCommand;
		private List<InspectionLocation> activeLocations = List.of(new InspectionLocation("location-1", "Activo"));
		private int createdDetailsCount;
		private Integer maxInspectionNumber;
		private Integer maxInspectionNumberBySite;
		private Integer createdInspectionNumber;
		private Integer createdPreviousInspectionNumber;
		private String requestedPreviousInspectionSiteId;

		@Override
		public List<InspectionSummary> findAll() {
			return List.of();
		}

		@Override
		public Optional<InspectionSummary> findById(String inspectionId) {
			return Optional.of(summary(inspectionId));
		}

		@Override
		public Optional<InspectionSummary> findPreviousBySite(String siteId) {
			return Optional.empty();
		}

		@Override
		public Optional<InspectionSession> findSessionById(String inspectionId) {
			return Optional.empty();
		}

		@Override
		public boolean hasOpenInspectionOnSite(String siteId, String excludedInspectionId) {
			return false;
		}

		@Override
		public boolean isValidSiteHierarchy(String clientId, String siteGroupId, String siteId) {
			return true;
		}

		@Override
		public Integer findMaxInspectionNumber() {
			return maxInspectionNumber;
		}

		@Override
		public Integer findMaxInspectionNumberBySite(String siteId) {
			requestedPreviousInspectionSiteId = siteId;
			return maxInspectionNumberBySite;
		}

		@Override
		public List<InspectionLocation> findActiveLocationsBySite(String siteId) {
			return activeLocations;
		}

		@Override
		public String createInspection(
			UpsertInspectionCommand command,
			String statusId,
			int inspectionNumber,
			Integer previousInspectionNumber,
			int daysCount,
			String photosRoute,
			String userId
		) {
			this.createdCommand = command;
			this.createdInspectionNumber = inspectionNumber;
			this.createdPreviousInspectionNumber = previousInspectionNumber;
			return "inspection-1";
		}

		@Override
		public void createInspectionDetails(String inspectionId, String siteId, List<InspectionLocation> locations, String userId) {
			createdDetailsCount += locations.size();
		}

		@Override
		public void updateInspection(String inspectionId, UpsertInspectionCommand command, String statusId, int daysCount, String userId) {
		}

		@Override
		public void updateInspectionRelationsSite(String inspectionId, String currentSiteId, String newSiteId) {
		}

		@Override
		public void updateInspectionStatus(String inspectionId, String statusId, LocalDateTime endDate, int daysCount, String userId) {
		}

		@Override
		public void deactivateInspection(String inspectionId, String userId) {
		}

		private InspectionSummary summary(String inspectionId) {
			return new InspectionSummary(
				inspectionId,
				1,
				null,
				"client-1",
				"Cliente",
				"group-1",
				"Grupo",
				"site-1",
				"Sitio",
				InspectionStatusIds.IN_PROGRESS,
				"En progreso",
				createdCommand.startDate(),
				createdCommand.endDate(),
				1,
				1,
				"C",
				"public/Archivos_ETIC/inspecciones/1",
				true,
				true,
				true,
				true,
				true,
				true,
				List.of()
			);
		}
	}
}
