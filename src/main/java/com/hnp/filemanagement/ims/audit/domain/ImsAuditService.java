package com.hnp.filemanagement.ims.audit.domain;

import com.hnp.filemanagement.audit.domain.ActionEnum;
import com.hnp.filemanagement.audit.domain.EntityEnum;
import com.hnp.filemanagement.ims.audit.persistence.ImsAuditProgrammeRepository;
import com.hnp.filemanagement.ims.audit.persistence.ImsAuditReportRevisionRepository;
import com.hnp.filemanagement.ims.audit.persistence.ImsAuditSessionRepository;
import com.hnp.filemanagement.ims.audit.persistence.ImsAuditorAssignmentRepository;
import com.hnp.filemanagement.ims.audit.persistence.ImsFindingRepository;
import com.hnp.filemanagement.ims.core.domain.ImsConfidentiality;
import com.hnp.filemanagement.ims.core.domain.ImsNextStep;
import com.hnp.filemanagement.ims.core.domain.ImsNumberingService;
import com.hnp.filemanagement.ims.core.domain.ImsRecordEventService;
import com.hnp.filemanagement.ims.core.domain.ImsScopeService;
import com.hnp.filemanagement.ims.core.domain.ImsStandardService;
import com.hnp.filemanagement.ims.core.domain.OrgUnitService;
import com.hnp.filemanagement.ims.core.persistence.ImsListQuery;
import com.hnp.filemanagement.ims.core.web.ImsPagination.PageSlice;
import com.hnp.filemanagement.ims.document.domain.DocxTemplateEngine;
import com.hnp.filemanagement.ims.port.ImsAuditPort;
import com.hnp.filemanagement.ims.port.ImsContent;
import com.hnp.filemanagement.ims.port.ImsDocumentPort;
import com.hnp.filemanagement.ims.port.ImsIdentityPort;
import com.hnp.filemanagement.notification.domain.NotificationKind;
import com.hnp.filemanagement.notification.domain.NotificationService;
import com.hnp.filemanagement.shared.exception.BusinessException;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.shared.exception.ResourceNotFoundException;
import com.hnp.filemanagement.shared.util.JalaliDate;
import jakarta.persistence.EntityManager;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * ISO 19011 Audit Programme, Session, Finding, and Frozen Report Revision service (roadmap 8.16).
 */
@Service
@Transactional(readOnly = true)
public class ImsAuditService {

    public static final String SUBJECT_PROGRAMME = "AUDIT_PROGRAMME";
    public static final String SUBJECT_SESSION = "AUDIT_SESSION";
    public static final String SUBJECT_FINDING = "FINDING";

    private static final Set<String> VALID_AUDIT_TYPES = Set.of("INTERNAL", "EXTERNAL");
    private static final Set<String> VALID_FINDING_TYPES = Set.of("MAJ", "MIN", "OFI", "PO", "REFERENCE");
    private static final JsonMapper JSON = JsonMapper.builder().build();

    public record ProgrammeDTO(
            int id, String externalId, String code, int jalaliYear, String auditType, String title,
            String scope, String objectives, Integer ownerUnitId, String ownerUnitName,
            int coordinatorUserId, String coordinatorName, String status,
            ImsConfidentiality confidentiality, LocalDate plannedStartDate, LocalDate plannedEndDate,
            int sessionCount, Instant createdAt
    ) {}

    public record SessionDTO(
            int id, String externalId, int programmeId, String programmeExternalId, String programmeCode,
            String code, String title, Integer auditedUnitId, String auditedUnitName,
            int leadAuditorUserId, String leadAuditorName, Integer standardEditionId,
            String status, ImsConfidentiality confidentiality,
            LocalDate plannedDate, LocalDate actualDate, String summary,
            int findingCount, int nonconformityCount, Instant createdAt
    ) {}

    public record FindingDTO(
            int id, String externalId, int sessionId, String sessionExternalId, String code,
            String findingType, Integer auditedUnitId, String auditedUnitName,
            Integer editionId, Integer clauseId, String clauseLabel,
            String title, String description, String requirementText, String objectiveEvidence,
            String status, ImsConfidentiality confidentiality,
            String reviewerName, String reviewNote, Instant reviewedAt, Instant createdAt
    ) {}

    public record ReportRevisionDTO(
            int id, String externalId, int revisionNumber, String formCode, String reason,
            String issuedByName, Instant issuedAt, ImsDocumentPort.DocumentRef fileRef
    ) {}

    private final EntityManager entityManager;
    private final ImsAuditProgrammeRepository programmeRepository;
    private final ImsAuditSessionRepository sessionRepository;
    private final ImsAuditorAssignmentRepository assignmentRepository;
    private final ImsFindingRepository findingRepository;
    private final ImsAuditReportRevisionRepository reportRevisionRepository;
    private final ImsNumberingService numberingService;
    private final OrgUnitService orgUnitService;
    private final ImsStandardService standardService;
    private final ImsScopeService scopeService;
    private final ImsRecordEventService eventService;
    private final DocxTemplateEngine docxEngine;
    private final ImsDocumentPort documentPort;
    private final ImsIdentityPort identityPort;
    private final ImsAuditPort auditPort;
    private final NotificationService notificationService;
    private final JalaliDate jalaliDate;
    private final Clock clock;

    public ImsAuditService(EntityManager entityManager,
                           ImsAuditProgrammeRepository programmeRepository,
                           ImsAuditSessionRepository sessionRepository,
                           ImsAuditorAssignmentRepository assignmentRepository,
                           ImsFindingRepository findingRepository,
                           ImsAuditReportRevisionRepository reportRevisionRepository,
                           ImsNumberingService numberingService,
                           OrgUnitService orgUnitService,
                           ImsStandardService standardService,
                           ImsScopeService scopeService,
                           ImsRecordEventService eventService,
                           DocxTemplateEngine docxEngine,
                           ImsDocumentPort documentPort,
                           ImsIdentityPort identityPort,
                           ImsAuditPort auditPort,
                           NotificationService notificationService,
                           JalaliDate jalaliDate,
                           Clock clock) {
        this.entityManager = entityManager;
        this.programmeRepository = programmeRepository;
        this.sessionRepository = sessionRepository;
        this.assignmentRepository = assignmentRepository;
        this.findingRepository = findingRepository;
        this.reportRevisionRepository = reportRevisionRepository;
        this.numberingService = numberingService;
        this.orgUnitService = orgUnitService;
        this.standardService = standardService;
        this.scopeService = scopeService;
        this.eventService = eventService;
        this.docxEngine = docxEngine;
        this.documentPort = documentPort;
        this.identityPort = identityPort;
        this.auditPort = auditPort;
        this.notificationService = notificationService;
        this.jalaliDate = jalaliDate;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ Programmes

    public List<OrgUnitService.OrgUnitDTO> programmeUnits(int userId) {
        return scopeService.selectableUnits(orgUnitService.listActive(), userId, true,
                identityPort.hasAuthority(userId, "IMS_AUDIT_MANAGE"));
    }

    private static final Map<String, Collection<String>> CODES = Map.of(
            "audit_type", VALID_AUDIT_TYPES,
            "status", List.of("DRAFT", "SUBMITTED", "APPROVED", "IN_PROGRESS", "COMPLETED", "CANCELLED"));

    private static final String LATEST = "r.jalali_year DESC, r.id DESC";

    /** The audit programmes a person may see, the latest year first, a page at a time (roadmap 8.24). */
    public PageSlice<ProgrammeDTO> programmes(int principalId, String q, int page, int size) {
        var units = orgUnitService.mapAll();
        var query = visibleProgrammes(principalId, q, units);
        var slice = query.page(LATEST, page, size, query.count());
        return slice.with(shown(slice.items(), units));
    }

    /** Every programme the search finds - for an export. */
    public List<ProgrammeDTO> listProgrammes(int principalId, String q) {
        var units = orgUnitService.mapAll();
        return shown(visibleProgrammes(principalId, q, units).all(LATEST), units);
    }

    public long countProgrammes(int principalId) {
        return visibleProgrammes(principalId, null, orgUnitService.mapAll()).count();
    }

    private ImsListQuery<ImsAuditProgramme> visibleProgrammes(int principalId, String q,
                                                              Map<Integer, OrgUnitService.OrgUnitDTO> units) {
        return new ImsListQuery<>(entityManager, ImsAuditProgramme.class, "ims_audit_programme r")
                .readableBy(scopeService.readScope(principalId, units.values()),
                        "r.coordinator_user_id = " + principalId + " OR r.created_by_user_id = " + principalId)
                .search(q, units.values(), CODES, null);
    }

    private List<ProgrammeDTO> shown(List<ImsAuditProgramme> rows, Map<Integer, OrgUnitService.OrgUnitDTO> units) {
        Map<Integer, ImsIdentityPort.UserSummary> users = identityPort.findUsersById(
                rows.stream().map(ImsAuditProgramme::getCoordinatorUserId).collect(Collectors.toSet()));
        Map<Integer, Long> sessions = rows.isEmpty() ? Map.of()
                : sessionRepository.countByProgramme(rows.stream().map(ImsAuditProgramme::getId).toList()).stream()
                .collect(Collectors.toMap(ImsAuditSessionRepository.SessionCount::getProgrammeId,
                        ImsAuditSessionRepository.SessionCount::getSessions));
        return rows.stream().map(p -> toProgrammeDto(p, units, users, sessions.getOrDefault(p.getId(), 0L).intValue())).toList();
    }

    @Transactional
    public ProgrammeDTO openProgramme(String externalId, int principalId) {
        ProgrammeDTO result = getProgramme(externalId, principalId);
        notificationService.markLinkRead(principalId, "/ims/audits/" + externalId);
        return result;
    }

    public ProgrammeDTO getProgramme(String externalId, int principalId) {
        ImsAuditProgramme p = requireProgramme(externalId);
        requireRead(p, principalId);
        Map<Integer, ImsIdentityPort.UserSummary> users = identityPort.findUsersById(Set.of(p.getCoordinatorUserId()));
        return toProgrammeDto(p, orgUnitService.mapAll(), users, sessionRepository.countByProgrammeId(p.getId()));
    }

    @Transactional
    public ProgrammeDTO createProgramme(int jalaliYear, String auditType, String title, String scope,
                                        String objectives, Integer ownerUnitId, Integer coordinatorUserId,
                                        LocalDate plannedStart, LocalDate plannedEnd,
                                        ImsConfidentiality confidentiality, int principalId) {
        String type = auditType == null ? "INTERNAL" : auditType.trim().toUpperCase();
        if (!VALID_AUDIT_TYPES.contains(type)) {
            throw new InvalidDataException("auditType must be INTERNAL or EXTERNAL");
        }
        String cleanTitle = requireText(title, "title");
        int year = jalaliYear <= 0 ? jalaliDate.monthOf(Instant.now(clock)).year() : jalaliYear;
        int coordinator = coordinatorUserId != null ? coordinatorUserId : principalId;
        identityPort.requireUser(coordinator);
        ImsConfidentiality conf = confidentiality != null ? confidentiality : ImsConfidentiality.ORDINARY;
        boolean ownUnit = identityPort.hasAuthority(principalId, "IMS_AUDIT_MANAGE")
                && identityPort.findUser(principalId).map(u -> java.util.Objects.equals(u.orgUnitId(), ownerUnitId)).orElse(false);
        scopeService.requireWrite(principalId, ownerUnitId, conf, ownUnit, "new audit programme");

        String code = numberingService.nextCode("AUD", String.valueOf(year));
        Instant now = Instant.now(clock);
        ImsAuditProgramme p = new ImsAuditProgramme();
        p.setExternalId(UUID.randomUUID().toString());
        p.setCode(code);
        p.setJalaliYear(year);
        p.setAuditType(type);
        p.setTitle(cleanTitle);
        p.setScope(cleanOpt(scope));
        p.setObjectives(cleanOpt(objectives));
        p.setOwnerUnitId(ownerUnitId);
        p.setCoordinatorUserId(coordinator);
        p.setStatus("DRAFT");
        p.setConfidentiality(conf);
        p.setPlannedStartDate(plannedStart);
        p.setPlannedEndDate(plannedEnd);
        p.setCreatedByUserId(principalId);
        p.setCreatedAt(now);
        p.setUpdatedAt(now);
        programmeRepository.save(p);

        eventService.record(SUBJECT_PROGRAMME, p.getId(), "CREATE", null, "DRAFT", principalId, null,
                Map.of("code", code, "year", year, "type", type));
        auditPort.record(EntityEnum.ImsAuditProgramme, p.getId(), ActionEnum.CREATE, principalId,
                "CREATE AUDIT PROGRAMME", "Create audit programme " + code);
        return toProgrammeDto(p, orgUnitService.mapAll(), identityPort.findUsersById(Set.of(coordinator)), 0);
    }

    /** Where a programme, and a session, may go from each state, the usual way on first. */
    private static final Map<String, List<String>> NEXT_OF_PROGRAMME = Map.of(
            "DRAFT", List.of("SUBMITTED", "CANCELLED"),
            "SUBMITTED", List.of("APPROVED", "DRAFT", "CANCELLED"),
            "APPROVED", List.of("IN_PROGRESS", "CANCELLED"),
            "IN_PROGRESS", List.of("COMPLETED", "CANCELLED"));
    private static final Map<String, List<String>> NEXT_OF_SESSION = Map.of(
            "PLANNED", List.of("IN_PROGRESS", "CANCELLED"),
            "IN_PROGRESS", List.of("REVIEW_PENDING", "CANCELLED"),
            "REVIEW_PENDING", List.of("REPORT_APPROVED", "IN_PROGRESS"),
            "REPORT_APPROVED", List.of("COMPLETED"));

    /** What the programme's page offers this person next: approving is an approver's alone. */
    public List<ImsNextStep> nextSteps(ProgrammeDTO programme, int principalId) {
        return offered(NEXT_OF_PROGRAMME.getOrDefault(programme.status(), List.of()), "APPROVED", principalId);
    }

    /** What the session's page offers this person next: approving its report is an approver's alone. */
    public List<ImsNextStep> nextSteps(SessionDTO session, int principalId) {
        return offered(NEXT_OF_SESSION.getOrDefault(session.status(), List.of()), "REPORT_APPROVED", principalId);
    }

    private List<ImsNextStep> offered(List<String> next, String approval, int principalId) {
        return next.stream().filter(to -> !approval.equals(to) || identityPort.hasAuthority(principalId, "IMS_AUDIT_APPROVE"))
                .map(to -> new ImsNextStep(to, "CANCELLED".equals(to), to.equals(next.getFirst()))).toList();
    }

    @Transactional
    public void transitionProgramme(String externalId, String targetStatus, String reason, int principalId) {
        ImsAuditProgramme p = requireWritableProgramme(externalId, principalId);
        String from = p.getStatus();
        String to = targetStatus.trim().toUpperCase();
        if (!NEXT_OF_PROGRAMME.getOrDefault(from, List.of()).contains(to)) {
            throw new BusinessException("cannot transition audit programme from " + from + " to " + to);
        }
        if ("APPROVED".equals(to)) {
            requireApprover(principalId);
        }
        Instant now = Instant.now(clock);
        p.setStatus(to);
        p.setUpdatedAt(now);
        if ("APPROVED".equals(to)) {
            p.setApprovedByUserId(principalId);
            p.setApprovedAt(now);
            if (!p.getCoordinatorUserId().equals(principalId)) {
                notificationService.notifyUser(p.getCoordinatorUserId(), NotificationKind.AUDIT_APPROVED,
                        "برنامه ممیزی تأیید شد: " + p.getCode(), p.getTitle(),
                        SUBJECT_PROGRAMME, p.getId(), "/ims/audits/" + p.getExternalId(), null);
            }
        }
        eventService.record(SUBJECT_PROGRAMME, p.getId(), "TRANSITION_" + to, from, to, principalId, reason, null);
        auditPort.record(EntityEnum.ImsAuditProgramme, p.getId(), ActionEnum.UPDATE_VALUES, principalId,
                "TRANSITION AUDIT PROGRAMME", p.getCode() + " " + from + " -> " + to);
    }

    // ------------------------------------------------------------------ Sessions

    public List<SessionDTO> listSessions(String programmeExternalId, int principalId) {
        ImsAuditProgramme p = requireProgramme(programmeExternalId);
        requireRead(p, principalId);
        Map<Integer, OrgUnitService.OrgUnitDTO> units = orgUnitService.mapAll();
        List<ImsAuditSession> rows = sessionRepository.findByProgrammeIdOrderByPlannedDateAscIdAsc(p.getId()).stream()
                .filter(s -> scopeService.canRead(principalId, s.getAuditedUnitId(), s.getConfidentiality(),
                        isSessionParticipant(s, principalId)))
                .toList();
        Map<Integer, ImsIdentityPort.UserSummary> users = identityPort.findUsersById(
                rows.stream().map(ImsAuditSession::getLeadAuditorUserId).collect(Collectors.toSet()));
        Map<Integer, ImsFindingRepository.FindingCount> counts = countFindings(rows.stream().map(ImsAuditSession::getId).toList());
        return rows.stream().map(s -> toSessionDto(s, p, units, users, counts)).toList();
    }

    @Transactional
    public SessionDTO openSession(String sessionExternalId, int principalId) {
        SessionDTO result = getSession(sessionExternalId, principalId);
        notificationService.markLinkRead(principalId, "/ims/audits/sessions/" + sessionExternalId);
        return result;
    }

    public SessionDTO getSession(String sessionExternalId, int principalId) {
        ImsAuditSession s = requireSession(sessionExternalId);
        scopeService.requireRead(principalId, s.getAuditedUnitId(), s.getConfidentiality(),
                isSessionParticipant(s, principalId), "audit session " + s.getCode());
        ImsAuditProgramme p = programmeRepository.findById(s.getProgrammeId()).orElseThrow();
        return toSessionDto(s, p, orgUnitService.mapAll(),
                identityPort.findUsersById(Set.of(s.getLeadAuditorUserId())), countFindings(List.of(s.getId())));
    }

    @Transactional
    public SessionDTO createSession(String programmeExternalId, String title, Integer auditedUnitId,
                                    Integer leadAuditorUserId, Integer standardEditionId,
                                    LocalDate plannedDate, String summary, int principalId) {
        ImsAuditProgramme p = requireWritableProgramme(programmeExternalId, principalId);
        String cleanTitle = requireText(title, "title");
        int lead = leadAuditorUserId != null ? leadAuditorUserId : principalId;
        identityPort.requireUser(lead);

        String code = numberingService.nextCode("SES", p.getCode());
        Instant now = Instant.now(clock);
        ImsAuditSession s = new ImsAuditSession();
        s.setExternalId(UUID.randomUUID().toString());
        s.setProgrammeId(p.getId());
        s.setCode(code);
        s.setTitle(cleanTitle);
        s.setAuditedUnitId(auditedUnitId);
        s.setLeadAuditorUserId(lead);
        s.setStandardEditionId(standardEditionId);
        s.setStatus("PLANNED");
        s.setConfidentiality(p.getConfidentiality());
        s.setPlannedDate(plannedDate);
        s.setSummary(cleanOpt(summary));
        s.setCreatedByUserId(principalId);
        s.setCreatedAt(now);
        s.setUpdatedAt(now);
        sessionRepository.save(s);

        ImsAuditorAssignment leadAssign = new ImsAuditorAssignment();
        leadAssign.setSessionId(s.getId());
        leadAssign.setUserId(lead);
        leadAssign.setRole("LEAD");
        leadAssign.setCreatedAt(now);
        assignmentRepository.save(leadAssign);

        eventService.record(SUBJECT_SESSION, s.getId(), "CREATE", null, "PLANNED", principalId, null,
                Map.of("code", code, "programme", p.getCode()));
        auditPort.record(EntityEnum.ImsAuditSession, s.getId(), ActionEnum.CREATE, principalId,
                "CREATE AUDIT SESSION", "Create audit session " + code);
        return toSessionDto(s, p, orgUnitService.mapAll(), identityPort.findUsersById(Set.of(lead)), Map.of());
    }

    @Transactional
    public void transitionSession(String sessionExternalId, String targetStatus, String reason, int principalId) {
        ImsAuditSession s = requireWritableSession(sessionExternalId, principalId);
        String from = s.getStatus();
        String to = targetStatus.trim().toUpperCase();
        if (!NEXT_OF_SESSION.getOrDefault(from, List.of()).contains(to)) {
            throw new BusinessException("cannot transition audit session from " + from + " to " + to);
        }
        if ("REPORT_APPROVED".equals(to)) {
            requireApprover(principalId);
        }
        Instant now = Instant.now(clock);
        s.setStatus(to);
        if ("IN_PROGRESS".equals(to) && s.getActualDate() == null) {
            s.setActualDate(LocalDate.ofInstant(now, clock.getZone()));
        }
        s.setUpdatedAt(now);
        eventService.record(SUBJECT_SESSION, s.getId(), "TRANSITION_" + to, from, to, principalId, reason, null);
        auditPort.record(EntityEnum.ImsAuditSession, s.getId(), ActionEnum.UPDATE_VALUES, principalId,
                "TRANSITION AUDIT SESSION", s.getCode() + " " + from + " -> " + to);
    }

    // ------------------------------------------------------------------ Findings

    public List<FindingDTO> listFindings(String sessionExternalId, int principalId) {
        ImsAuditSession s = requireSession(sessionExternalId);
        scopeService.requireRead(principalId, s.getAuditedUnitId(), s.getConfidentiality(),
                isSessionParticipant(s, principalId), "audit session " + s.getCode());
        Map<Integer, OrgUnitService.OrgUnitDTO> units = orgUnitService.mapAll();
        Map<Integer, ImsStandardService.ClauseDTO> clauses = standardService.listClauses(null).stream()
                .collect(Collectors.toMap(ImsStandardService.ClauseDTO::id, c -> c));
        List<ImsFinding> rows = findingRepository.findBySessionIdOrderByIdAsc(s.getId()).stream()
                .filter(f -> scopeService.canRead(principalId, f.getAuditedUnitId(), f.getConfidentiality(),
                        isSessionParticipant(s, principalId) || f.getCreatedByUserId().equals(principalId)))
                .toList();
        Set<Integer> userIds = rows.stream().map(ImsFinding::getReviewerUserId)
                .filter(java.util.Objects::nonNull).collect(Collectors.toSet());
        Map<Integer, ImsIdentityPort.UserSummary> users = identityPort.findUsersById(userIds);
        return rows.stream().map(f -> toFindingDto(f, s, units, clauses, users)).toList();
    }

    public FindingDTO getFinding(String findingExternalId, int principalId) {
        ImsFinding f = requireFinding(findingExternalId);
        ImsAuditSession s = sessionRepository.findById(f.getSessionId()).orElseThrow();
        scopeService.requireRead(principalId, f.getAuditedUnitId(), f.getConfidentiality(),
                isSessionParticipant(s, principalId) || f.getCreatedByUserId().equals(principalId),
                "finding " + f.getCode());
        Map<Integer, ImsStandardService.ClauseDTO> clauses = standardService.listClauses(f.getEditionId()).stream()
                .collect(Collectors.toMap(ImsStandardService.ClauseDTO::id, c -> c));
        Map<Integer, ImsIdentityPort.UserSummary> users = f.getReviewerUserId() == null ? Map.of()
                : identityPort.findUsersById(Set.of(f.getReviewerUserId()));
        return toFindingDto(f, s, orgUnitService.mapAll(), clauses, users);
    }

    @Transactional
    public FindingDTO createFinding(String sessionExternalId, String findingType, Integer clauseId,
                                    String title, String description, String requirementText,
                                    String objectiveEvidence, ImsConfidentiality confidentiality,
                                    int principalId) {
        ImsAuditSession s = requireWritableSession(sessionExternalId, principalId);
        String type = findingType == null ? "MIN" : findingType.trim().toUpperCase();
        if (!VALID_FINDING_TYPES.contains(type)) {
            throw new InvalidDataException("invalid findingType: " + findingType);
        }
        String cleanTitle = requireText(title, "title");
        String cleanDesc = requireText(description, "description");

        Integer editionId = null;
        if (clauseId != null) {
            ImsStandardService.ClauseDTO clause = standardService.listClauses(null).stream()
                    .filter(c -> c.id() == clauseId).findFirst()
                    .orElseThrow(() -> new ResourceNotFoundException("clause not found, id=" + clauseId));
            editionId = clause.editionId();
        }

        ImsAuditProgramme p = programmeRepository.findById(s.getProgrammeId()).orElseThrow();
        String code = numberingService.nextCode("FND", String.valueOf(p.getJalaliYear()));
        Instant now = Instant.now(clock);
        ImsFinding f = new ImsFinding();
        f.setExternalId(UUID.randomUUID().toString());
        f.setSessionId(s.getId());
        f.setCode(code);
        f.setFindingType(type);
        f.setAuditedUnitId(s.getAuditedUnitId());
        f.setEditionId(editionId);
        f.setClauseId(clauseId);
        f.setTitle(cleanTitle);
        f.setDescription(cleanDesc);
        f.setRequirementText(cleanOpt(requirementText));
        f.setObjectiveEvidence(cleanOpt(objectiveEvidence));
        f.setStatus("DRAFT");
        // Never less than its session's: the form says ORDINARY unless somebody changes it, and a CAPA case
        // opened from the finding would carry a confidential audit to everybody in the unit.
        f.setConfidentiality(confidentiality != null && confidentiality.compareTo(s.getConfidentiality()) > 0
                ? confidentiality : s.getConfidentiality());
        f.setCreatedByUserId(principalId);
        f.setCreatedAt(now);
        f.setUpdatedAt(now);
        findingRepository.save(f);

        eventService.record(SUBJECT_FINDING, f.getId(), "CREATE", null, "DRAFT", principalId, null,
                Map.of("code", code, "type", type));
        auditPort.record(EntityEnum.ImsFinding, f.getId(), ActionEnum.CREATE, principalId,
                "CREATE AUDIT FINDING", "Create finding " + code + " (" + type + ")");
        return getFinding(f.getExternalId(), principalId);
    }

    @Transactional
    public void submitFinding(String findingExternalId, int principalId) {
        ImsFinding f = requireWritableFinding(findingExternalId, principalId);
        if (!"DRAFT".equals(f.getStatus()) && !"RETURNED".equals(f.getStatus())) {
            throw new BusinessException("finding cannot be submitted from " + f.getStatus());
        }
        String from = f.getStatus();
        f.setStatus("SUBMITTED");
        f.setUpdatedAt(Instant.now(clock));
        eventService.record(SUBJECT_FINDING, f.getId(), "SUBMIT", from, "SUBMITTED", principalId, null, null);
        auditPort.record(EntityEnum.ImsFinding, f.getId(), ActionEnum.UPDATE_VALUES, principalId,
                "SUBMIT AUDIT FINDING", "Submit finding " + f.getCode());
    }

    @Transactional
    public void reviewFinding(String findingExternalId, boolean approve, String note, int principalId) {
        ImsFinding f = requireWritableFinding(findingExternalId, principalId);
        if (!"SUBMITTED".equals(f.getStatus()) && !"DRAFT".equals(f.getStatus())) {
            throw new BusinessException("finding cannot be reviewed from " + f.getStatus());
        }
        if (!approve && (note == null || note.isBlank())) {
            throw new InvalidDataException("a reason is required when returning a finding", "ims.error.reasonRequired");
        }
        String from = f.getStatus();
        String to = approve ? "APPROVED" : "RETURNED";
        Instant now = Instant.now(clock);
        f.setStatus(to);
        f.setReviewerUserId(principalId);
        f.setReviewNote(cleanOpt(note));
        f.setReviewedAt(now);
        f.setUpdatedAt(now);

        eventService.record(SUBJECT_FINDING, f.getId(), approve ? "APPROVE" : "RETURN", from, to,
                principalId, note, null);
        auditPort.record(EntityEnum.ImsFinding, f.getId(), ActionEnum.UPDATE_VALUES, principalId,
                approve ? "APPROVE AUDIT FINDING" : "RETURN AUDIT FINDING",
                (approve ? "Approve " : "Return ") + f.getCode());

        if (!f.getCreatedByUserId().equals(principalId)) {
            ImsAuditSession s = sessionRepository.findById(f.getSessionId()).orElseThrow();
            notificationService.notifyUser(f.getCreatedByUserId(),
                    approve ? NotificationKind.FINDING_APPROVED : NotificationKind.FINDING_RETURNED,
                    (approve ? "یافته تأیید شد: " : "یافته برگشت داده شد: ") + f.getCode(),
                    f.getTitle(), SUBJECT_FINDING, f.getId(), "/ims/audits/sessions/" + s.getExternalId(), null);
        }
    }

    /** Amends an approved finding with a mandatory reason, preserving prior text in append-only history (8.16). */
    @Transactional
    public void amendApprovedFinding(String findingExternalId, String newDescription, String reason, int principalId) {
        if (reason == null || reason.isBlank()) {
            throw new InvalidDataException("amendment reason is required", "ims.error.reasonRequired");
        }
        ImsFinding f = requireWritableFinding(findingExternalId, principalId);
        if (!"APPROVED".equals(f.getStatus())) {
            throw new BusinessException("only APPROVED findings are amended; edit DRAFT directly");
        }
        String before = f.getDescription();
        f.setDescription(requireText(newDescription, "description"));
        f.setUpdatedAt(Instant.now(clock));
        eventService.record(SUBJECT_FINDING, f.getId(), "AMEND", "APPROVED", "APPROVED", principalId, reason,
                Map.of("descriptionBefore", before, "descriptionAfter", f.getDescription()));
        auditPort.record(EntityEnum.ImsFinding, f.getId(), ActionEnum.UPDATE_VALUES, principalId,
                "AMEND AUDIT FINDING", "Amend approved finding " + f.getCode() + ": " + reason.trim());
    }

    // ------------------------------------------------------------------ Frozen Report Issuance

    public List<ReportRevisionDTO> listReportRevisions(String sessionExternalId, int principalId) {
        ImsAuditSession s = requireSession(sessionExternalId);
        scopeService.requireRead(principalId, s.getAuditedUnitId(), s.getConfidentiality(),
                isSessionParticipant(s, principalId), "audit session " + s.getCode());
        List<ImsAuditReportRevision> revs = reportRevisionRepository.findBySessionIdOrderByRevisionNumberDesc(s.getId());
        Map<Integer, ImsIdentityPort.UserSummary> users = identityPort.findUsersById(
                revs.stream().map(ImsAuditReportRevision::getIssuedByUserId).collect(Collectors.toSet()));
        return revs.stream().map(r -> new ReportRevisionDTO(
                r.getId(), r.getExternalId(), r.getRevisionNumber(), r.getFormCode(), r.getReason(),
                users.containsKey(r.getIssuedByUserId()) ? users.get(r.getIssuedByUserId()).displayLabel() : "#" + r.getIssuedByUserId(),
                r.getIssuedAt(),
                r.getFileDetailsId() == null ? null : documentPort.resolveForViewer(r.getFileInfoId(), r.getFileDetailsId(), principalId)
        )).toList();
    }

    /**
     * Freezes an immutable JSONB snapshot of the session and its findings and renders an RTL Persian
     * Word ({@code .docx}) Audit Report, storing it into DMS if a target folder is configured.
     */
    @Transactional
    public ReportRevisionDTO issueReportRevision(String sessionExternalId, String formCode, String reason,
                                                 Integer targetFolderId, int principalId) {
        ImsAuditSession s = requireWritableSession(sessionExternalId, principalId);
        List<ImsAuditReportRevision> prior = reportRevisionRepository.findBySessionIdOrderByRevisionNumberDesc(s.getId());
        int nextRev = prior.isEmpty() ? 1 : prior.get(0).getRevisionNumber() + 1;
        if (nextRev > 1 && (reason == null || reason.isBlank())) {
            throw new InvalidDataException("a reason is required to re-issue a published audit report",
                    "ims.error.reasonRequired");
        }

        ImsAuditProgramme p = programmeRepository.findById(s.getProgrammeId()).orElseThrow();
        List<FindingDTO> findings = listFindings(sessionExternalId, principalId);
        Map<Integer, OrgUnitService.OrgUnitDTO> units = orgUnitService.mapAll();
        String unitName = s.getAuditedUnitId() != null && units.containsKey(s.getAuditedUnitId())
                ? units.get(s.getAuditedUnitId()).name() : "-";
        String leadName = identityPort.findUser(s.getLeadAuditorUserId())
                .map(ImsIdentityPort.UserSummary::displayLabel).orElse("#" + s.getLeadAuditorUserId());

        long maj = findings.stream().filter(f -> "MAJ".equals(f.findingType())).count();
        long min = findings.stream().filter(f -> "MIN".equals(f.findingType())).count();
        long ofi = findings.stream().filter(f -> "OFI".equals(f.findingType())).count();
        long po = findings.stream().filter(f -> "PO".equals(f.findingType())).count();

        Instant now = Instant.now(clock);
        String cleanFormCode = (formCode == null || formCode.isBlank()) ? "FR-IMS-AUD-001" : formCode.trim().toUpperCase();

        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("formCode", cleanFormCode);
        snapshot.put("revision", nextRev);
        snapshot.put("programmeCode", p.getCode());
        snapshot.put("sessionCode", s.getCode());
        snapshot.put("sessionTitle", s.getTitle());
        snapshot.put("auditedUnit", unitName);
        snapshot.put("leadAuditor", leadName);
        snapshot.put("issuedAt", now.toString());
        snapshot.put("counts", Map.of("MAJ", maj, "MIN", min, "OFI", ofi, "PO", po));
        snapshot.put("findings", findings.stream().map(f -> Map.of(
                "code", f.code(), "type", f.findingType(), "title", f.title(),
                "clause", f.clauseLabel() == null ? "-" : f.clauseLabel(),
                "status", f.status(), "description", f.description())).toList());

        Integer folderId = resolveAuditUnitFolder(s.getAuditedUnitId(), "Audit-Reports", principalId);
        Integer storedFileInfoId = null;
        Integer storedFileDetailsId = null;
        if (folderId != null) {
            byte[] docx = renderAuditReportDocx(p, s, unitName, leadName, cleanFormCode, nextRev, findings, now);
            String fileName = s.getCode() + "-Report-R" + nextRev + ".docx";
            ImsDocumentPort.StoredDocument stored = documentPort.storeGeneratedFile(
                    folderId, fileName, DocxTemplateEngine.DOCX_CONTENT_TYPE, docx,
                    "گزارش رسمی ممیزی " + s.getCode() + " (ویرایش " + nextRev + ")", principalId);
            storedFileInfoId = stored.fileInfoId();
            storedFileDetailsId = stored.fileDetailsId();
        }

        ImsAuditReportRevision rev = new ImsAuditReportRevision();
        rev.setExternalId(UUID.randomUUID().toString());
        rev.setSessionId(s.getId());
        rev.setRevisionNumber(nextRev);
        rev.setFormCode(cleanFormCode);
        rev.setSnapshotJson(serialize(snapshot));
        rev.setFileInfoId(storedFileInfoId);
        rev.setFileDetailsId(storedFileDetailsId);
        rev.setReason(cleanOpt(reason));
        rev.setIssuedByUserId(principalId);
        rev.setIssuedAt(now);
        reportRevisionRepository.save(rev);

        eventService.record(SUBJECT_SESSION, s.getId(), "ISSUE_REPORT", s.getStatus(), s.getStatus(),
                principalId, reason, Map.of("revision", nextRev, "formCode", cleanFormCode));
        auditPort.record(EntityEnum.ImsAuditSession, s.getId(), ActionEnum.UPDATE_VALUES, principalId,
                "ISSUE AUDIT REPORT", "Issue report rev " + nextRev + " for session " + s.getCode());

        return new ReportRevisionDTO(rev.getId(), rev.getExternalId(), nextRev, cleanFormCode, rev.getReason(),
                identityPort.findUser(principalId).map(ImsIdentityPort.UserSummary::displayLabel).orElse("#" + principalId),
                now, storedFileDetailsId == null ? null : documentPort.resolveForViewer(storedFileInfoId, storedFileDetailsId, principalId));
    }

    /**
     * Uploads an audit evidence file directly into the audited unit's hierarchical DMS folder under
     * the configured IMS root ({@code {IMS_ROOT}/{Unit}/Audits}) and links it to the audit session.
     */
    @Transactional
    public ImsDocumentPort.StoredDocument uploadSessionEvidence(String sessionExternalId, String fileName,
                                                                String contentType, ImsContent content,
                                                                String purpose, String rawReference,
                                                                String note, int principalId) {
        if (ImsContent.isMissing(content) || fileName == null || fileName.isBlank()) {
            throw new InvalidDataException("evidence file is required", "ims.document.error.fileRequired");
        }
        ImsAuditSession s = requireWritableSession(sessionExternalId, principalId);
        documentPort.requireImsRootFolderId();
        Integer folderId = resolveAuditUnitFolder(s.getAuditedUnitId(), "Audits", principalId);
        String cleanFileName = s.getCode() + "-" + fileName.trim().replaceAll("[\\\\/:*?\"<>|]", "-");
        String safeType = (contentType == null || contentType.isBlank()) ? "application/octet-stream" : contentType;
        ImsDocumentPort.StoredDocument stored = documentPort.storeUploadedFile(
                folderId, cleanFileName, safeType, content,
                "مستند شواهد ممیزی " + s.getCode() + (note != null && !note.isBlank() ? " — " + note.trim() : ""),
                principalId);
        eventService.record(SUBJECT_SESSION, s.getId(), "UPLOAD_EVIDENCE", s.getStatus(), s.getStatus(),
                principalId, note, Map.of("file", stored.fileName(), "fileDetailsId", stored.fileDetailsId()));
        auditPort.record(EntityEnum.ImsAuditSession, s.getId(), ActionEnum.UPDATE_VALUES, principalId,
                "UPLOAD AUDIT EVIDENCE", "Upload evidence " + stored.fileName() + " to session " + s.getCode());
        return stored;
    }

    private Integer resolveAuditUnitFolder(Integer auditedUnitId, String leafFolder, int principalId) {
        documentPort.requireImsRootFolderId();
        List<String> segments = new ArrayList<>();
        if (auditedUnitId != null) {
            segments.addAll(orgUnitService.hierarchyNamesOf(auditedUnitId));
        }
        segments.add(leafFolder);
        return documentPort.ensureImsHierarchy(segments, principalId).orElseThrow();
    }

    /** Generates an on-the-fly RTL Persian Word ({@code .docx}) report for direct download. */
    public byte[] exportSessionReportDocx(String sessionExternalId, int principalId) {
        ImsAuditSession s = requireSession(sessionExternalId);
        scopeService.requireRead(principalId, s.getAuditedUnitId(), s.getConfidentiality(),
                isSessionParticipant(s, principalId), "audit session " + s.getCode());
        ImsAuditProgramme p = programmeRepository.findById(s.getProgrammeId()).orElseThrow();
        List<FindingDTO> findings = listFindings(sessionExternalId, principalId);
        Map<Integer, OrgUnitService.OrgUnitDTO> units = orgUnitService.mapAll();
        String unitName = s.getAuditedUnitId() != null && units.containsKey(s.getAuditedUnitId())
                ? units.get(s.getAuditedUnitId()).name() : "-";
        String leadName = identityPort.findUser(s.getLeadAuditorUserId())
                .map(ImsIdentityPort.UserSummary::displayLabel).orElse("#" + s.getLeadAuditorUserId());
        return renderAuditReportDocx(p, s, unitName, leadName, "FR-IMS-AUD-001", 1, findings, Instant.now(clock));
    }

    private byte[] renderAuditReportDocx(ImsAuditProgramme p, ImsAuditSession s, String unitName,
                                         String leadName, String formCode, int revNum,
                                         List<FindingDTO> findings, Instant issuedAt) {
        Map<String, String> kv = new LinkedHashMap<>();
        kv.put("کد فرم", formCode + " — ویرایش " + revNum);
        kv.put("کد برنامه / جلسه", p.getCode() + " / " + s.getCode());
        kv.put("عنوان جلسه", s.getTitle());
        kv.put("واحد ممیزی‌شده", unitName);
        kv.put("سرممیز", leadName);
        kv.put("تاریخ صدور", jalaliDate.format(issuedAt));

        List<String> headers = List.of("کد یافته", "نوع", "بند استاندارد", "عنوان و شرح", "وضعیت");
        List<List<String>> rows = new ArrayList<>();
        for (FindingDTO f : findings) {
            rows.add(List.of(
                    f.code(),
                    f.findingType(),
                    f.clauseLabel() != null ? f.clauseLabel() : "-",
                    f.title() + " — " + f.description(),
                    f.status()));
        }
        return docxEngine.createSimpleRtlDocx("گزارش ممیزی — " + s.getCode(), p.getTitle(), kv, headers, rows);
    }

    /** The finding a CAPA case is opened from - refused unless this person may read it. */
    public ImsFinding requireReadableFinding(String externalId, int principalId) {
        ImsFinding f = requireFinding(externalId);
        ImsAuditSession s = sessionRepository.findById(f.getSessionId()).orElseThrow();
        scopeService.requireRead(principalId, f.getAuditedUnitId(), f.getConfidentiality(),
                isSessionParticipant(s, principalId) || f.getCreatedByUserId().equals(principalId),
                "finding " + f.getCode());
        return f;
    }

    /** Whoever manages audits may ask for an approval; giving it is a permission of its own. */
    private void requireApprover(int principalId) {
        if (!identityPort.hasAuthority(principalId, "IMS_AUDIT_APPROVE")) {
            throw new AccessDeniedException("IMS_AUDIT_APPROVE is needed to approve an audit");
        }
    }

    // The permission on an endpoint says what kind of work a person does; these say on which records -
    // their unit's, those they take part in, and never above their clearance.

    private void requireRead(ImsAuditProgramme p, int principalId) {
        scopeService.requireRead(principalId, p.getOwnerUnitId(), p.getConfidentiality(),
                isProgrammeParticipant(p, principalId), "audit programme " + p.getCode());
    }

    private ImsAuditProgramme requireWritableProgramme(String externalId, int principalId) {
        ImsAuditProgramme p = requireProgramme(externalId);
        scopeService.requireWrite(principalId, p.getOwnerUnitId(), p.getConfidentiality(),
                isProgrammeParticipant(p, principalId), "audit programme " + p.getCode());
        return p;
    }

    private ImsAuditSession requireWritableSession(String externalId, int principalId) {
        ImsAuditSession s = requireSession(externalId);
        scopeService.requireWrite(principalId, s.getAuditedUnitId(), s.getConfidentiality(),
                isSessionParticipant(s, principalId), "audit session " + s.getCode());
        return s;
    }

    private ImsFinding requireWritableFinding(String externalId, int principalId) {
        ImsFinding f = requireFinding(externalId);
        ImsAuditSession s = sessionRepository.findById(f.getSessionId()).orElseThrow();
        scopeService.requireWrite(principalId, f.getAuditedUnitId(), f.getConfidentiality(),
                isSessionParticipant(s, principalId) || f.getCreatedByUserId().equals(principalId),
                "finding " + f.getCode());
        return f;
    }

    private static boolean isProgrammeParticipant(ImsAuditProgramme p, int userId) {
        return p.getCoordinatorUserId().equals(userId) || p.getCreatedByUserId().equals(userId);
    }

    private boolean isSessionParticipant(ImsAuditSession s, int userId) {
        return s.getLeadAuditorUserId().equals(userId)
                || s.getCreatedByUserId().equals(userId)
                || assignmentRepository.existsBySessionIdAndUserId(s.getId(), userId);
    }

    private ImsAuditProgramme requireProgramme(String externalId) {
        return programmeRepository.findByExternalId(externalId)
                .orElseThrow(() -> new ResourceNotFoundException("audit programme not found"));
    }

    private ImsAuditSession requireSession(String externalId) {
        return sessionRepository.findByExternalId(externalId)
                .orElseThrow(() -> new ResourceNotFoundException("audit session not found"));
    }

    private ImsFinding requireFinding(String externalId) {
        return findingRepository.findByExternalId(externalId)
                .orElseThrow(() -> new ResourceNotFoundException("audit finding not found"));
    }

    private ProgrammeDTO toProgrammeDto(ImsAuditProgramme p, Map<Integer, OrgUnitService.OrgUnitDTO> units,
                                        Map<Integer, ImsIdentityPort.UserSummary> users, int sessions) {
        OrgUnitService.OrgUnitDTO unit = p.getOwnerUnitId() == null ? null : units.get(p.getOwnerUnitId());
        ImsIdentityPort.UserSummary coord = users.get(p.getCoordinatorUserId());
        return new ProgrammeDTO(p.getId(), p.getExternalId(), p.getCode(), p.getJalaliYear(), p.getAuditType(),
                p.getTitle(), p.getScope(), p.getObjectives(), p.getOwnerUnitId(),
                unit != null ? unit.name() : null, p.getCoordinatorUserId(),
                coord != null ? coord.displayLabel() : "#" + p.getCoordinatorUserId(),
                p.getStatus(), p.getConfidentiality(), p.getPlannedStartDate(), p.getPlannedEndDate(),
                sessions, p.getCreatedAt());
    }

    private Map<Integer, ImsFindingRepository.FindingCount> countFindings(List<Integer> sessionIds) {
        return sessionIds.isEmpty() ? Map.of() : findingRepository.countBySession(sessionIds).stream()
                .collect(Collectors.toMap(ImsFindingRepository.FindingCount::getSessionId, c -> c));
    }

    private SessionDTO toSessionDto(ImsAuditSession s, ImsAuditProgramme p,
                                    Map<Integer, OrgUnitService.OrgUnitDTO> units,
                                    Map<Integer, ImsIdentityPort.UserSummary> users,
                                    Map<Integer, ImsFindingRepository.FindingCount> counts) {
        OrgUnitService.OrgUnitDTO unit = s.getAuditedUnitId() == null ? null : units.get(s.getAuditedUnitId());
        ImsIdentityPort.UserSummary lead = users.get(s.getLeadAuditorUserId());
        ImsFindingRepository.FindingCount count = counts.get(s.getId());
        int findings = count == null ? 0 : (int) count.getFindings();
        int ncCount = count == null ? 0 : (int) count.getNonconformities();
        return new SessionDTO(s.getId(), s.getExternalId(), p.getId(), p.getExternalId(), p.getCode(),
                s.getCode(), s.getTitle(), s.getAuditedUnitId(), unit != null ? unit.name() : null,
                s.getLeadAuditorUserId(), lead != null ? lead.displayLabel() : "#" + s.getLeadAuditorUserId(),
                s.getStandardEditionId(), s.getStatus(), s.getConfidentiality(),
                s.getPlannedDate(), s.getActualDate(), s.getSummary(), findings, ncCount, s.getCreatedAt());
    }

    private FindingDTO toFindingDto(ImsFinding f, ImsAuditSession s,
                                    Map<Integer, OrgUnitService.OrgUnitDTO> units,
                                    Map<Integer, ImsStandardService.ClauseDTO> clauses,
                                    Map<Integer, ImsIdentityPort.UserSummary> users) {
        OrgUnitService.OrgUnitDTO unit = f.getAuditedUnitId() == null ? null : units.get(f.getAuditedUnitId());
        ImsStandardService.ClauseDTO clause = f.getClauseId() == null ? null : clauses.get(f.getClauseId());
        String clauseLabel = clause != null ? clause.code() + " — " + clause.title() : null;
        String reviewer = f.getReviewerUserId() == null ? null
                : (users.containsKey(f.getReviewerUserId()) ? users.get(f.getReviewerUserId()).displayLabel() : "#" + f.getReviewerUserId());
        return new FindingDTO(f.getId(), f.getExternalId(), s.getId(), s.getExternalId(), f.getCode(),
                f.getFindingType(), f.getAuditedUnitId(), unit != null ? unit.name() : null,
                f.getEditionId(), f.getClauseId(), clauseLabel,
                f.getTitle(), f.getDescription(), f.getRequirementText(), f.getObjectiveEvidence(),
                f.getStatus(), f.getConfidentiality(), reviewer, f.getReviewNote(), f.getReviewedAt(), f.getCreatedAt());
    }

    private static String requireText(String v, String field) {
        if (v == null || v.isBlank()) {
            throw new InvalidDataException(field + " is required", "ims.error.requiredField");
        }
        return v.trim();
    }

    private static String cleanOpt(String v) {
        return v == null || v.isBlank() ? null : v.trim();
    }

    private static String serialize(Object obj) {
        try {
            return JSON.writeValueAsString(obj);
        } catch (Exception e) {
            return "{}";
        }
    }
}
