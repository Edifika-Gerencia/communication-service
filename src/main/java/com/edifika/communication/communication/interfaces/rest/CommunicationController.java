package com.edifika.communication.communication.interfaces.rest;

import com.edifika.communication.communication.domain.model.valueobjects.AnnouncementPriority;
import com.edifika.communication.communication.domain.model.valueobjects.AnnouncementStatus;
import com.edifika.communication.communication.domain.services.CommunicationCommandService;
import com.edifika.communication.communication.domain.services.CommunicationQueryService;
import com.edifika.communication.communication.infrastructure.persistence.jpa.repositories.AnnouncementReadRepository;
import com.edifika.communication.communication.interfaces.rest.resources.*;
import com.edifika.communication.communication.interfaces.rest.transform.AnnouncementResourceFromEntityAssembler;
import com.edifika.communication.shared.infrastructure.clients.NotificationClient;
import com.edifika.communication.shared.infrastructure.clients.ResidentialClient;
import com.edifika.communication.shared.infrastructure.exception.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.*;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api/v1/announcements")
public class CommunicationController {

    private final CommunicationCommandService commandService;
    private final CommunicationQueryService queryService;
    private final AnnouncementReadRepository readRepository;
    private final ResidentialClient residential;
    private final NotificationClient notifier;

    public CommunicationController(CommunicationCommandService commandService, CommunicationQueryService queryService,
                                   AnnouncementReadRepository readRepository, ResidentialClient residential, NotificationClient notifier) {
        this.commandService = commandService;
        this.queryService = queryService;
        this.readRepository = readRepository;
        this.residential = residential;
        this.notifier = notifier;
    }

    private static boolean isAdmin(Authentication a) {
        return a.getAuthorities().stream().anyMatch(g -> g.getAuthority().equals("ROLE_ADMIN"));
    }

    private static Long userId(Authentication a) {
        if (!(a.getDetails() instanceof Long id)) throw new ApiException("Token sin identificador de usuario", 401);
        return id;
    }

    private Set<Long> myBuildings() {
        return residential.myUnits().stream().map(ResidentialClient.UserUnit::idBuilding).collect(Collectors.toSet());
    }

    private void requireOwn(Long buildingId) {
        if (!residential.myBuildingIds().contains(buildingId)) throw new ApiException("No tienes acceso a este edificio", 403);
    }

    @PostMapping
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<AnnouncementResource> createAnnouncement(@RequestBody CreateAnnouncementResource r, Authentication auth) {
        if (r.buildingId() == null) throw new ApiException("Selecciona el edificio", 400);
        if (r.title() == null || r.title().isBlank() || r.title().length() > 150) throw new ApiException("El titulo es obligatorio (max. 150 caracteres)", 400);
        if (r.description() == null || r.description().isBlank() || r.description().length() > 500) throw new ApiException("El resumen es obligatorio (max. 500 caracteres)", 400);
        if (r.message() == null || r.message().isBlank() || r.message().length() > 5000) throw new ApiException("El mensaje es obligatorio (max. 5000 caracteres)", 400);
        requireOwn(r.buildingId());
        var resource = new CreateAnnouncementResource(r.buildingId(), userId(auth), r.title().trim(), r.description().trim(),
                r.message().trim(), r.priority() == null ? AnnouncementPriority.NORMAL : r.priority());
        var announcement = commandService.createAnnouncement(resource);
        try {
            residential.residentsByBuilding(r.buildingId()).stream().filter(x -> "ACTIVE".equals(x.status()))
                    .map(ResidentialClient.UserUnit::idUser).distinct()
                    .forEach(uid -> notifier.notifyUser(uid, "Comunicado: " + resource.title(), resource.description()));
        } catch (Exception ignored) { /* las notificaciones son opcionales */ }
        return ResponseEntity.status(HttpStatus.CREATED).body(AnnouncementResourceFromEntityAssembler.toResourceFromEntity(announcement));
    }

    /** Admin: comunicados de un edificio (todos). Residente: solo publicados de sus edificios. */
    @GetMapping
    public ResponseEntity<List<AnnouncementResource>> getAnnouncements(@RequestParam(required = false) Long buildingId, Authentication auth) {
        Set<Long> buildings;
        boolean admin = isAdmin(auth);
        if (admin) {
            if (buildingId == null) throw new ApiException("Indica el edificio", 400);
            requireOwn(buildingId);
            buildings = Set.of(buildingId);
        } else {
            var mine = myBuildings();
            if (buildingId != null && !mine.contains(buildingId)) throw new ApiException("No tienes acceso a este edificio", 403);
            buildings = buildingId != null ? Set.of(buildingId) : mine;
        }
        var list = buildings.stream().flatMap(b -> queryService.getAnnouncementsByBuildingId(b).stream())
                .filter(a -> admin || a.getStatus() == AnnouncementStatus.PUBLISHED)
                .sorted(Comparator.comparing((com.edifika.communication.communication.domain.model.aggregates.Announcement a) -> a.getCreatedAt()).reversed())
                .map(AnnouncementResourceFromEntityAssembler::toResourceFromEntity).toList();
        return ResponseEntity.ok(list);
    }

    @GetMapping("/{announcementId}")
    public ResponseEntity<AnnouncementResource> getAnnouncementById(@PathVariable Long announcementId, Authentication auth) {
        var a = queryService.getAnnouncementById(announcementId);
        if (isAdmin(auth)) requireOwn(a.getBuildingId());
        if (!isAdmin(auth) && (a.getStatus() != AnnouncementStatus.PUBLISHED || !myBuildings().contains(a.getBuildingId())))
            throw new ApiException("No tienes acceso a este comunicado", 403);
        return ResponseEntity.ok(AnnouncementResourceFromEntityAssembler.toResourceFromEntity(a));
    }

    /** Ids de comunicados que el usuario ya leyo. */
    @GetMapping("/reads/me")
    public List<Long> myReads(Authentication auth) {
        return readRepository.findByUserId(userId(auth)).stream().map(r -> r.getAnnouncementId()).toList();
    }

    @PostMapping("/{announcementId}/read")
    public ResponseEntity<?> markAsRead(@PathVariable Long announcementId, Authentication auth) {
        var a = queryService.getAnnouncementById(announcementId);
        if (isAdmin(auth)) requireOwn(a.getBuildingId());
        else if (!myBuildings().contains(a.getBuildingId())) throw new ApiException("No tienes acceso a este comunicado", 403);
        commandService.markAnnouncementAsRead(announcementId, new MarkAnnouncementAsReadResource(userId(auth)));
        return ResponseEntity.ok().build();
    }

    @PutMapping("/{announcementId}/archive")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<AnnouncementResource> archiveAnnouncement(@PathVariable Long announcementId) {
        requireOwn(queryService.getAnnouncementById(announcementId).getBuildingId());
        return ResponseEntity.ok(AnnouncementResourceFromEntityAssembler.toResourceFromEntity(commandService.archiveAnnouncement(announcementId)));
    }

    @GetMapping("/{announcementId}/metrics")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<AnnouncementMetricsResource> getMetrics(@PathVariable Long announcementId) {
        var a = queryService.getAnnouncementById(announcementId);
        requireOwn(a.getBuildingId());
        long total = residential.residentsByBuilding(a.getBuildingId()).stream()
                .filter(x -> "ACTIVE".equals(x.status())).map(ResidentialClient.UserUnit::idUser).distinct().count();
        long read = readRepository.countByAnnouncementId(announcementId);
        double pct = total == 0 ? 0 : Math.round(Math.min(read, total) * 10000.0 / total) / 100.0;
        return ResponseEntity.ok(new AnnouncementMetricsResource(announcementId, total, read, pct));
    }
}
