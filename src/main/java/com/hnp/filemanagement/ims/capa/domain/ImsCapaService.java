package com.hnp.filemanagement.ims.capa.domain;

import com.hnp.filemanagement.audit.domain.ActionEnum;
import com.hnp.filemanagement.audit.domain.EntityEnum;
import com.hnp.filemanagement.ims.ImsProperties;
import com.hnp.filemanagement.ims.audit.domain.ImsAuditService;
import com.hnp.filemanagement.ims.audit.domain.ImsFinding;
import com.hnp.filemanagement.ims.capa.persistence.ImsActionCaseRepository;
import com.hnp.filemanagement.ims.capa.persistence.ImsActionCaseSourceRepository;
import com.hnp.filemanagement.ims.capa.persistence.ImsEffectivenessAssessmentRepository;
import com.hnp.filemanagement.ims.capa.persistence.ImsRootCauseRepository;
import com.hnp.filemanagement.ims.core.domain.ImsConfidentiality;
import com.hnp.filemanagement.ims.core.domain.ImsNextStep;
import com.hnp.filemanagement.ims.core.domain.ImsNumberingService;
import com.hnp.filemanagement.ims.core.domain.ImsRecordEventService;
import com.hnp.filemanagement.ims.core.domain.ImsScopeService;
import com.hnp.filemanagement.ims.core.domain.ImsSearchKey;
import com.hnp.filemanagement.ims.core.domain.OrgUnitService;
import com.hnp.filemanagement.ims.core.persistence.ImsListQuery;
import com.hnp.filemanagement.ims.core.web.ImsPagination.PageSlice;
import com.hnp.filemanagement.ims.port.ImsAuditPort;
import com.hnp.filemanagement.ims.port.ImsIdentityPort;
import com.hnp.filemanagement.notification.domain.NotificationKind;
import com.hnp.filemanagement.notification.domain.NotificationService;
import com.hnp.filemanagement.shared.exception.BusinessException;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.shared.exception.ResourceNotFoundException;
import com.hnp.filemanagement.shared.util.JalaliDate;
import com.hnp.filemanagement.shared.util.SearchKey;
import jakarta.persistence.EntityManager;
import com.hnp.filemanagement.task.domain.WorkTaskDTO;
import com.hnp.filemanagement.task.domain.WorkTaskPriority;
import com.hnp.filemanagement.task.domain.WorkTaskService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * ISO 9001 §10.2 Corrective Action & Improvement (CAPA) service (roadmap 8.17).
 *
 * <p>Enforces:
 * <ul>
 *   <li>Idempotent creation from an approved audit finding (CAPA-AC-01): {@code PO} and
 *       {@code REFERENCE} findings cannot open a CAPA case; retrying on an {@code APPROVED}
 *       {@code MAJ}/{@code MIN}/{@code OFI} returns the same case.</li>
 *   <li>Strict ISO lifecycle transitions via explicit commands (WF-12), never arbitrary status edits.</li>
 *   <li>Conservative ISO guard: a {@code NONCONFORMITY} can never be closed with {@code NO_ACTION_REQUIRED}.</li>
 *   <li>Case closing re-checks that all action tasks are {@code VERIFIED} or {@code CANCELLED} and
 *       that the latest effectiveness assessment is {@code EFFECTIVE}.</li>
 *   <li>An {@code INEFFECTIVE} assessment reopens the case cleanly ({@code REOPENED}) while preserving
 *       all previous rounds.</li>
 * </ul>
 */
@Service
@Transactional(readOnly = true)
public class ImsCapaService {

    public static final String SUBJECT_TYPE = "CAPA_CASE";

    /** Where a case's effectiveness can be judged: work on it has started, and it is not closed. */
    private static final Set<String> ASSESSABLE =
            Set.of("IN_PROGRESS", "PENDING_VERIFICATION", "PENDING_EFFECTIVENESS", "REOPENED");

    public record ActionCaseDTO(
            int id, String externalId, String code, String caseType, String severity, String priority,
            String title, String problemStatement, String immediateCorrection,
            Integer ownerUnitId, String ownerUnitName, int ownerUserId, String ownerName,
            String reviewDecision, String reviewNote, boolean mocRequired,
            String effectivenessCriteria, LocalDate dueDate, boolean overdue,
            String status, ImsConfidentiality confidentiality,
            Instant closedAt, int version, Instant createdAt
    ) {}

    public record RootCauseDTO(int id, String method, String analysisText, String authorName, Instant createdAt) {}

    public record EffectivenessDTO(int id, int roundNumber, LocalDate dueDate, String criteria,
                                   String decision, Integer scorePercent, String assessorName,
                                   String notes, Instant assessedAt, Instant createdAt) {}

    private final EntityManager entityManager;
    private final ImsActionCaseRepository caseRepository;
    private final ImsActionCaseSourceRepository sourceRepository;
    private final ImsRootCauseRepository rootCauseRepository;
    private final ImsEffectivenessAssessmentRepository effectivenessRepository;
    private final ImsAuditService auditService;
    private final WorkTaskService workTaskService;
    private final ImsNumberingService numberingService;
    private final OrgUnitService orgUnitService;
    private final ImsScopeService scopeService;
    private final ImsRecordEventService eventService;
    private final ImsIdentityPort identityPort;
    private final ImsAuditPort auditPort;
    private final NotificationService notificationService;
    private final ImsProperties properties;
    private final JalaliDate jalaliDate;
    private final Clock clock;

    public ImsCapaService(EntityManager entityManager,
                          ImsActionCaseRepository caseRepository,
                          ImsActionCaseSourceRepository sourceRepository,
                          ImsRootCauseRepository rootCauseRepository,
                          ImsEffectivenessAssessmentRepository effectivenessRepository,
                          ImsAuditService auditService,
                          WorkTaskService workTaskService,
                          ImsNumberingService numberingService,
                          OrgUnitService orgUnitService,
                          ImsScopeService scopeService,
                          ImsRecordEventService eventService,
                          ImsIdentityPort identityPort,
                          ImsAuditPort auditPort,
                          NotificationService notificationService,
                          ImsProperties properties,
                          JalaliDate jalaliDate,
                          Clock clock) {
        this.entityManager = entityManager;
        this.caseRepository = caseRepository;
        this.sourceRepository = sourceRepository;
        this.rootCauseRepository = rootCauseRepository;
        this.effectivenessRepository = effectivenessRepository;
        this.auditService = auditService;
        this.workTaskService = workTaskService;
        this.numberingService = numberingService;
        this.orgUnitService = orgUnitService;
        this.scopeService = scopeService;
        this.eventService = eventService;
        this.identityPort = identityPort;
        this.auditPort = auditPort;
        this.notificationService = notificationService;
        this.properties = properties;
        this.jalaliDate = jalaliDate;
        this.clock = clock;
    }

    /** What the list of cases is narrowed to: by its search box, by {@link View}, and by an owner unit. */
    public record Filter(String q, View view, Integer unitId) {
        public static final Filter NONE = new Filter(null, View.ALL, null);
    }

    /** The parts of the list a person looks for: what is still to be done, what is late, what is finished. */
    public enum View {
        ALL("TRUE"),
        OPEN("r.status NOT IN ('CLOSED', 'NO_ACTION_REQUIRED')"),
        OVERDUE(OPEN.condition + " AND r.due_date < :today"),
        CLOSED("r.status IN ('CLOSED', 'NO_ACTION_REQUIRED')");

        private final String condition;

        View(String condition) {
            this.condition = condition;
        }

        public String key() {
            return name().toLowerCase(Locale.ROOT);
        }

        /** The one named; every case for none, or for one nobody knows. */
        public static View of(String key) {
            for (View view : values()) {
                if (view.name().equalsIgnoreCase(key == null ? "" : key.trim())) {
                    return view;
                }
            }
            return ALL;
        }
    }

    /** How many cases answer the filter in each view, whichever is being shown. */
    public record Counts(long all, long open, long overdue, long closed) {
        long of(View view) {
            return switch (view) {
                case ALL -> all;
                case OPEN -> open;
                case OVERDUE -> overdue;
                case CLOSED -> closed;
            };
        }
    }

    public record CasePage(PageSlice<ActionCaseDTO> slice, Counts counts) {}

    private static final Map<String, Collection<String>> CODES = Map.of(
            "case_type", List.of("NONCONFORMITY", "IMPROVEMENT"),
            "status", List.of("DRAFT", "SUBMITTED", "UNDER_REVIEW", "ACTION_REQUIRED", "DEFERRED", "NO_ACTION_REQUIRED",
                    "IN_PROGRESS", "PENDING_VERIFICATION", "PENDING_EFFECTIVENESS", "CLOSED", "REOPENED"));

    private static final String NEWEST = "r.created_at DESC, r.id DESC";

    /** The cases a person may see, the newest first, a page at a time (roadmap 8.24). */
    public CasePage page(int principalId, Filter filter, int page, int size) {
        var units = orgUnitService.mapAll();
        Counts counts = counts(principalId, filter, units);
        var slice = in(filter.view(), visible(principalId, filter, units))
                .page(NEWEST, page, size, counts.of(filter.view()));
        return new CasePage(slice.with(shown(slice.items(), units)), counts);
    }

    /** Every case the filter finds - for an export. */
    public List<ActionCaseDTO> listVisible(int principalId, Filter filter) {
        var units = orgUnitService.mapAll();
        return shown(in(filter.view(), visible(principalId, filter, units)).all(NEWEST), units);
    }

    public Counts counts(int principalId, Filter filter) {
        return counts(principalId, filter, orgUnitService.mapAll());
    }

    private Counts counts(int principalId, Filter filter, Map<Integer, OrgUnitService.OrgUnitDTO> units) {
        Object[] row = visible(principalId, filter, units).with("today", today()).figures(Stream.of(View.values())
                .map(view -> "count(*) FILTER (WHERE " + view.condition + ")").collect(Collectors.joining(", ")));
        return new Counts(((Number) row[0]).longValue(), ((Number) row[1]).longValue(),
                ((Number) row[2]).longValue(), ((Number) row[3]).longValue());
    }

    private ImsListQuery<ImsActionCase> visible(int principalId, Filter filter,
                                                Map<Integer, OrgUnitService.OrgUnitDTO> units) {
        var query = new ImsListQuery<>(entityManager, ImsActionCase.class, "ims_action_case r")
                .readableBy(scopeService.readScope(principalId, units.values()),
                        "r.owner_user_id = " + principalId + " OR r.created_by_user_id = " + principalId);
        if (filter.unitId() != null) {
            query.where("r.owner_unit_id = :unitId", "unitId", filter.unitId());
        }
        Integer[] owners = ownersNamed(SearchKey.forSearch(filter.q()));
        if (owners.length > 0) {
            query.with("owners", owners);
        }
        return query.search(filter.q(), units.values(), CODES, owners.length == 0 ? null : "r.owner_user_id = ANY(:owners)");
    }

    private ImsListQuery<ImsActionCase> in(View view, ImsListQuery<ImsActionCase> query) {
        return view == View.OVERDUE ? query.where(view.condition, "today", today()) : query.where(view.condition);
    }

    private LocalDate today() {
        return LocalDate.ofInstant(Instant.now(clock), clock.getZone());
    }

    private Integer[] ownersNamed(String term) {
        return term.isEmpty() ? new Integer[0]
                : ImsListQuery.ints(identityPort.findUsersById(caseRepository.findOwnerIds()).values().stream()
                .filter(user -> ImsSearchKey.matches(term, user.displayLabel())).map(ImsIdentityPort.UserSummary::id).toList());
    }

    private List<ActionCaseDTO> shown(List<ImsActionCase> rows, Map<Integer, OrgUnitService.OrgUnitDTO> units) {
        Map<Integer, ImsIdentityPort.UserSummary> users = identityPort.findUsersById(
                rows.stream().map(ImsActionCase::getOwnerUserId).collect(Collectors.toSet()));
        LocalDate today = today();
        return rows.stream().map(c -> toDto(c, units, users, today)).toList();
    }

    @Transactional
    public ActionCaseDTO openCase(String externalId, int principalId) {
        ActionCaseDTO result = getByExternalId(externalId, principalId);
        notificationService.markLinkRead(principalId, "/ims/capa/" + externalId);
        return result;
    }

    public ActionCaseDTO getByExternalId(String externalId, int principalId) {
        ImsActionCase c = requireReadableCase(externalId, principalId);
        LocalDate today = LocalDate.ofInstant(Instant.now(clock), clock.getZone());
        return toDto(c, orgUnitService.mapAll(), identityPort.findUsersById(Set.of(c.getOwnerUserId())), today);
    }

    public List<RootCauseDTO> listRootCauses(String caseExternalId, int principalId) {
        ImsActionCase c = requireReadableCase(caseExternalId, principalId);
        List<ImsRootCause> rows = rootCauseRepository.findByActionCaseIdOrderByCreatedAtAsc(c.getId());
        Map<Integer, ImsIdentityPort.UserSummary> users = identityPort.findUsersById(
                rows.stream().map(ImsRootCause::getAuthorUserId).collect(Collectors.toSet()));
        return rows.stream().map(rc -> new RootCauseDTO(rc.getId(), rc.getMethod(), rc.getAnalysisText(),
                users.containsKey(rc.getAuthorUserId()) ? users.get(rc.getAuthorUserId()).displayLabel() : "#" + rc.getAuthorUserId(),
                rc.getCreatedAt())).toList();
    }

    public List<EffectivenessDTO> listAssessments(String caseExternalId, int principalId) {
        ImsActionCase c = requireReadableCase(caseExternalId, principalId);
        List<ImsEffectivenessAssessment> rows = effectivenessRepository.findByActionCaseIdOrderByRoundNumberDesc(c.getId());
        Map<Integer, ImsIdentityPort.UserSummary> users = identityPort.findUsersById(
                rows.stream().map(ImsEffectivenessAssessment::getAssessorUserId).collect(Collectors.toSet()));
        return rows.stream().map(ea -> new EffectivenessDTO(ea.getId(), ea.getRoundNumber(), ea.getDueDate(),
                ea.getCriteria(), ea.getDecision(), ea.getScorePercent(),
                users.containsKey(ea.getAssessorUserId()) ? users.get(ea.getAssessorUserId()).displayLabel() : "#" + ea.getAssessorUserId(),
                ea.getNotes(), ea.getAssessedAt(), ea.getCreatedAt())).toList();
    }

    @Transactional
    public ActionCaseDTO createManual(String caseType, String severity, String priority, String title,
                                      String problemStatement, String immediateCorrection,
                                      Integer ownerUnitId, Integer ownerUserId, LocalDate dueDate,
                                      String effectivenessCriteria, boolean mocRequired,
                                      ImsConfidentiality confidentiality, int principalId) {
        String type = caseType == null ? "NONCONFORMITY" : caseType.trim().toUpperCase();
        if (!type.equals("NONCONFORMITY") && !type.equals("IMPROVEMENT")) {
            throw new InvalidDataException("caseType must be NONCONFORMITY or IMPROVEMENT");
        }
        String sev = severity == null ? "NONE" : severity.trim().toUpperCase();
        if (!Set.of("MAJ", "MIN", "NONE").contains(sev)) {
            throw new InvalidDataException("invalid severity: " + severity);
        }
        String prio = priority == null ? "MEDIUM" : priority.trim().toUpperCase();
        if (!Set.of("LOW", "MEDIUM", "HIGH", "CRITICAL").contains(prio)) {
            prio = "MEDIUM";
        }
        String cleanTitle = requireText(title, "title");
        String cleanProblem = requireText(problemStatement, "problemStatement");
        int owner = ownerUserId != null ? ownerUserId : principalId;
        identityPort.requireUser(owner);
        ImsConfidentiality conf = confidentiality != null ? confidentiality : ImsConfidentiality.ORDINARY;
        scopeService.requireWrite(principalId, ownerUnitId, conf, false, "new CAPA case");

        Instant now = Instant.now(clock);
        int year = jalaliDate.monthOf(now).year();
        String code = numberingService.nextCode("CAPA", String.valueOf(year));

        ImsActionCase c = new ImsActionCase();
        c.setExternalId(UUID.randomUUID().toString());
        c.setCode(code);
        c.setCaseType(type);
        c.setSeverity(sev);
        c.setPriority(prio);
        c.setTitle(cleanTitle);
        c.setProblemStatement(cleanProblem);
        c.setImmediateCorrection(cleanOpt(immediateCorrection));
        c.setOwnerUnitId(ownerUnitId);
        c.setOwnerUserId(owner);
        c.setMocRequired(mocRequired);
        c.setEffectivenessCriteria(cleanOpt(effectivenessCriteria));
        c.setDueDate(dueDate);
        c.setStatus("DRAFT");
        c.setConfidentiality(conf);
        c.setCreatedByUserId(principalId);
        c.setCreatedAt(now);
        c.setUpdatedAt(now);
        caseRepository.save(c);

        eventService.record(SUBJECT_TYPE, c.getId(), "CREATE", null, "DRAFT", principalId, null,
                Map.of("code", code, "type", type, "severity", sev));
        auditPort.record(EntityEnum.ImsActionCase, c.getId(), ActionEnum.CREATE, principalId,
                "CREATE CAPA CASE", "Create CAPA case " + code);

        if (owner != principalId) {
            notificationService.notifyUser(owner, NotificationKind.CAPA_ASSIGNED,
                    "پرونده اقدام اصلاحی جدید: " + code, cleanTitle,
                    SUBJECT_TYPE, c.getId(), "/ims/capa/" + c.getExternalId(),
                    "capa-assigned:" + c.getId() + ":" + owner);
        }
        LocalDate today = LocalDate.ofInstant(now, clock.getZone());
        return toDto(c, orgUnitService.mapAll(), identityPort.findUsersById(Set.of(owner)), today);
    }

    /**
     * Idempotently opens a CAPA case from an {@code APPROVED} finding ({@code MAJ}/{@code MIN}/{@code OFI}).
     * Calling this twice for the same finding returns the exact same case (CAPA-AC-01).
     */
    @Transactional
    public ActionCaseDTO createFromFinding(String findingExternalId, Integer ownerUserId,
                                           LocalDate dueDate, int principalId) {
        ImsFinding finding = auditService.requireReadableFinding(findingExternalId, principalId);
        if (!"APPROVED".equals(finding.getStatus())) {
            throw new BusinessException("a CAPA case can only be opened from an APPROVED finding");
        }
        if ("PO".equals(finding.getFindingType()) || "REFERENCE".equals(finding.getFindingType())) {
            throw new BusinessException("positive observations and references do not generate CAPA cases");
        }

        Optional<ImsActionCaseSource> existing = sourceRepository.findBySourceTypeAndSourceId("FINDING", finding.getId());
        if (existing.isPresent()) {
            ImsActionCase existingCase = caseRepository.findById(existing.get().getActionCaseId()).orElseThrow();
            requireRead(existingCase, principalId);
            LocalDate today = LocalDate.ofInstant(Instant.now(clock), clock.getZone());
            return toDto(existingCase, orgUnitService.mapAll(),
                    identityPort.findUsersById(Set.of(existingCase.getOwnerUserId())), today);
        }

        boolean isNc = "MAJ".equals(finding.getFindingType()) || "MIN".equals(finding.getFindingType());
        String caseType = isNc ? "NONCONFORMITY" : "IMPROVEMENT";
        String severity = isNc ? finding.getFindingType() : "NONE";
        String priority = "MAJ".equals(finding.getFindingType()) ? "CRITICAL"
                : ("MIN".equals(finding.getFindingType()) ? "HIGH" : "MEDIUM");

        ActionCaseDTO created = createManual(caseType, severity, priority,
                finding.getCode() + ": " + finding.getTitle(),
                finding.getDescription(), null, finding.getAuditedUnitId(),
                ownerUserId != null ? ownerUserId : principalId, dueDate,
                "حذف ریشه عدم انطباق و عدم تکرار در ممیزی بعدی", false,
                finding.getConfidentiality(), principalId);

        ImsActionCaseSource src = new ImsActionCaseSource();
        src.setActionCaseId(created.id());
        src.setSourceType("FINDING");
        src.setSourceId(finding.getId());
        src.setCreatedAt(Instant.now(clock));
        sourceRepository.save(src);
        return created;
    }

    /** Where a case may go from each state, the usual way on first. */
    private static final Map<String, List<String>> NEXT = Map.of(
            "DRAFT", List.of("SUBMITTED", "ACTION_REQUIRED"),
            "SUBMITTED", List.of("UNDER_REVIEW", "ACTION_REQUIRED"),
            "UNDER_REVIEW", List.of("ACTION_REQUIRED", "DEFERRED", "NO_ACTION_REQUIRED"),
            "ACTION_REQUIRED", List.of("IN_PROGRESS"),
            "IN_PROGRESS", List.of("PENDING_VERIFICATION"),
            "PENDING_VERIFICATION", List.of("PENDING_EFFECTIVENESS", "IN_PROGRESS"),
            "PENDING_EFFECTIVENESS", List.of("CLOSED", "REOPENED"),
            "REOPENED", List.of("IN_PROGRESS", "ACTION_REQUIRED"),
            "CLOSED", List.of("REOPENED"));
    private static final Set<String> WITH_REASON = Set.of("DEFERRED", "NO_ACTION_REQUIRED", "REOPENED");

    /**
     * What the case's page offers next. Closing one is not among it: an assessment of its effectiveness does that,
     * and the page asks for one. Nor is ending a nonconformity without an action, which is refused.
     */
    public List<ImsNextStep> nextSteps(ActionCaseDTO c) {
        List<String> next = NEXT.getOrDefault(c.status(), List.of()).stream().filter(to -> !"CLOSED".equals(to))
                .filter(to -> !("NO_ACTION_REQUIRED".equals(to) && "NONCONFORMITY".equals(c.caseType()))).toList();
        return next.stream().map(to -> new ImsNextStep(to, WITH_REASON.contains(to),
                to.equals(next.getFirst()) && !WITH_REASON.contains(to))).toList();
    }

    /** Whether the case has come as far as an assessment of its effectiveness. */
    public boolean isAssessable(ActionCaseDTO c) {
        return ASSESSABLE.contains(c.status());
    }

    @Transactional
    public void transition(String caseExternalId, String targetStatus, String note, int principalId) {
        ImsActionCase c = requireWritableCase(caseExternalId, principalId);
        String from = c.getStatus();
        String to = targetStatus.trim().toUpperCase();

        // Conservative ISO 9001 guard (8.17): a nonconformity may NEVER be closed as NO_ACTION_REQUIRED.
        if ("NO_ACTION_REQUIRED".equals(to) && "NONCONFORMITY".equals(c.getCaseType())) {
            throw new BusinessException("a nonconformity cannot be closed with NO_ACTION_REQUIRED");
        }
        if (WITH_REASON.contains(to) && (note == null || note.isBlank())) {
            throw new InvalidDataException("a reason is required for this transition", "ims.error.reasonRequired");
        }

        if (!NEXT.getOrDefault(from, List.of()).contains(to)) {
            throw new BusinessException("cannot transition CAPA case from " + from + " to " + to);
        }

        // Entering PENDING_EFFECTIVENESS or CLOSED requires every action task to be VERIFIED or CANCELLED.
        if (("PENDING_EFFECTIVENESS".equals(to) || "CLOSED".equals(to))
                && workTaskService.hasOpenTasks(SUBJECT_TYPE, c.getId())) {
            throw new BusinessException("all action tasks must be verified or cancelled before " + to);
        }
        if ("CLOSED".equals(to)) {
            List<ImsEffectivenessAssessment> assessments = effectivenessRepository
                    .findByActionCaseIdOrderByRoundNumberDesc(c.getId());
            if (assessments.isEmpty() || !"EFFECTIVE".equals(assessments.get(0).getDecision())) {
                throw new BusinessException("case cannot be closed without an EFFECTIVE assessment");
            }
        }

        Instant now = Instant.now(clock);
        c.setStatus(to);
        if ("UNDER_REVIEW".equals(from)) {
            c.setReviewDecision(to);
            c.setReviewNote(cleanOpt(note));
        }
        if ("CLOSED".equals(to)) {
            c.setClosedAt(now);
            c.setClosedByUserId(principalId);
        }
        c.setUpdatedAt(now);

        eventService.record(SUBJECT_TYPE, c.getId(), "TRANSITION_" + to, from, to, principalId, note, null);
        auditPort.record(EntityEnum.ImsActionCase, c.getId(), ActionEnum.UPDATE_VALUES, principalId,
                "TRANSITION CAPA CASE", c.getCode() + " " + from + " -> " + to);

        if (!c.getOwnerUserId().equals(principalId)) {
            notificationService.notifyUser(c.getOwnerUserId(), NotificationKind.CAPA_STATUS_CHANGED,
                    "تغییر وضعیت پرونده " + c.getCode() + " ← " + to, note,
                    SUBJECT_TYPE, c.getId(), "/ims/capa/" + c.getExternalId(), null);
        }
    }

    @Transactional
    public RootCauseDTO addRootCause(String caseExternalId, String method, String analysisText, int principalId) {
        ImsActionCase c = requireWritableCase(caseExternalId, principalId);
        ImsRootCause rc = new ImsRootCause();
        rc.setActionCaseId(c.getId());
        rc.setMethod(method == null || method.isBlank() ? "5-WHY" : method.trim().toUpperCase());
        rc.setAnalysisText(requireText(analysisText, "analysisText"));
        rc.setAuthorUserId(principalId);
        rc.setCreatedAt(Instant.now(clock));
        rootCauseRepository.save(rc);
        eventService.record(SUBJECT_TYPE, c.getId(), "ADD_ROOT_CAUSE", c.getStatus(), c.getStatus(),
                principalId, rc.getMethod(), null);
        auditPort.record(EntityEnum.ImsActionCase, c.getId(), ActionEnum.UPDATE_VALUES, principalId,
                "ADD CAPA ROOT CAUSE", "Add root cause (" + rc.getMethod() + ") to " + c.getCode());
        return new RootCauseDTO(rc.getId(), rc.getMethod(), rc.getAnalysisText(),
                identityPort.findUser(principalId).map(ImsIdentityPort.UserSummary::displayLabel).orElse("#" + principalId),
                rc.getCreatedAt());
    }

    @Transactional
    public WorkTaskDTO addActionTask(String caseExternalId, String title, String description,
                                     Integer assigneeUserId, Integer verifierUserId,
                                     WorkTaskPriority priority, Instant dueAt, int principalId) {
        ImsActionCase c = requireWritableCase(caseExternalId, principalId);
        if ("CLOSED".equals(c.getStatus())) {
            throw new BusinessException("cannot add tasks to a closed CAPA case");
        }
        if (verifierUserId != null && !identityPort.hasAuthority(verifierUserId, "IMS_CAPA_VERIFY")) {
            // Only the one named may verify: without the permission the task would stop at them.
            throw new InvalidDataException("the named verifier may not verify", "ims.task.error.verifierNotAllowed");
        }
        WorkTaskDTO task = workTaskService.createTask(
                SUBJECT_TYPE, c.getId(), c.getOwnerUnitId(), "CAPA_ACTION",
                // Nobody named is the case's owner: a task of nobody would be in no inbox.
                title, description, assigneeUserId != null ? assigneeUserId : c.getOwnerUserId(), verifierUserId, priority, dueAt,
                "/ims/capa/" + c.getExternalId(), principalId);
        if ("DRAFT".equals(c.getStatus()) || "ACTION_REQUIRED".equals(c.getStatus()) || "REOPENED".equals(c.getStatus())) {
            String from = c.getStatus();
            c.setStatus("IN_PROGRESS");
            c.setUpdatedAt(Instant.now(clock));
            eventService.record(SUBJECT_TYPE, c.getId(), "START_ACTIONS", from, "IN_PROGRESS",
                    principalId, null, Map.of("taskId", task.id()));
        }
        return task;
    }

    /**
     * Records an effectiveness assessment round. If {@code INEFFECTIVE} (or score below configured
     * threshold), the case is automatically transitioned to {@code REOPENED} while preserving prior rounds.
     */
    @Transactional
    public EffectivenessDTO recordEffectiveness(String caseExternalId, String decision, Integer scorePercent,
                                                String criteria, String notes, int principalId) {
        ImsActionCase c = requireWritableCase(caseExternalId, principalId);
        // An assessment closes or reopens the case, so it may not skip the way there: a case nobody has acted
        // on has nothing to assess, and a closed one is reopened first, with a reason (ISO 9001 10.2).
        if (!ASSESSABLE.contains(c.getStatus())) {
            throw new BusinessException("effectiveness cannot be assessed while the case is " + c.getStatus());
        }
        if (workTaskService.hasOpenTasks(SUBJECT_TYPE, c.getId())) {
            throw new BusinessException("all CAPA tasks must be verified before effectiveness assessment");
        }
        String cleanDecision = decision == null ? "EFFECTIVE" : decision.trim().toUpperCase();
        if (!Set.of("EFFECTIVE", "INEFFECTIVE", "NEEDS_REVIEW").contains(cleanDecision)) {
            throw new InvalidDataException("invalid effectiveness decision: " + decision);
        }
        if (scorePercent != null && (scorePercent < 0 || scorePercent > 100)) {
            throw new InvalidDataException("scorePercent must be between 0 and 100");
        }
        if ("EFFECTIVE".equals(cleanDecision) && scorePercent != null
                && scorePercent < properties.effectivenessMinScore()) {
            throw new InvalidDataException(
                    "score " + scorePercent + "% is below minimum effectiveness threshold "
                            + properties.effectivenessMinScore() + "%",
                    "ims.capa.error.scoreBelowThreshold");
        }

        List<ImsEffectivenessAssessment> prior = effectivenessRepository
                .findByActionCaseIdOrderByRoundNumberDesc(c.getId());
        int nextRound = prior.isEmpty() ? 1 : prior.get(0).getRoundNumber() + 1;

        Instant now = Instant.now(clock);
        ImsEffectivenessAssessment ea = new ImsEffectivenessAssessment();
        ea.setActionCaseId(c.getId());
        ea.setRoundNumber(nextRound);
        ea.setCriteria(cleanOpt(criteria) != null ? cleanOpt(criteria) : c.getEffectivenessCriteria());
        ea.setDecision(cleanDecision);
        ea.setScorePercent(scorePercent);
        ea.setAssessorUserId(principalId);
        ea.setNotes(cleanOpt(notes));
        ea.setAssessedAt(now);
        ea.setCreatedAt(now);
        effectivenessRepository.save(ea);

        String from = c.getStatus();
        String to = "EFFECTIVE".equals(cleanDecision) ? "CLOSED"
                : ("INEFFECTIVE".equals(cleanDecision) ? "REOPENED" : "PENDING_EFFECTIVENESS");
        c.setStatus(to);
        if ("CLOSED".equals(to)) {
            c.setClosedAt(now);
            c.setClosedByUserId(principalId);
        }
        c.setUpdatedAt(now);

        eventService.record(SUBJECT_TYPE, c.getId(), "EFFECTIVENESS_" + cleanDecision, from, to,
                principalId, notes, Map.of("round", nextRound, "score", scorePercent == null ? -1 : scorePercent));
        auditPort.record(EntityEnum.ImsActionCase, c.getId(), ActionEnum.UPDATE_VALUES, principalId,
                "CAPA EFFECTIVENESS ASSESSMENT",
                "Round " + nextRound + " on " + c.getCode() + ": " + cleanDecision + " -> " + to);

        return new EffectivenessDTO(ea.getId(), nextRound, ea.getDueDate(), ea.getCriteria(),
                ea.getDecision(), ea.getScorePercent(),
                identityPort.findUser(principalId).map(ImsIdentityPort.UserSummary::displayLabel).orElse("#" + principalId),
                ea.getNotes(), ea.getAssessedAt(), ea.getCreatedAt());
    }

    private boolean isCaseParticipant(ImsActionCase c, int userId) {
        return c.getOwnerUserId().equals(userId) || c.getCreatedByUserId().equals(userId);
    }

    /**
     * Refuses unless this person may change the case: its unit, its confidentiality, or being its owner or
     * creator. The permission on the endpoint says what kind of work they do, never on which cases.
     */
    public void requireWriteAccess(String externalId, int principalId) {
        requireWritableCase(externalId, principalId);
    }

    private ImsActionCase requireReadableCase(String externalId, int principalId) {
        ImsActionCase c = requireCase(externalId);
        requireRead(c, principalId);
        return c;
    }

    private void requireRead(ImsActionCase c, int principalId) {
        scopeService.requireRead(principalId, c.getOwnerUnitId(), c.getConfidentiality(),
                isCaseParticipant(c, principalId), "CAPA case " + c.getCode());
    }

    private ImsActionCase requireWritableCase(String externalId, int principalId) {
        ImsActionCase c = requireCase(externalId);
        scopeService.requireWrite(principalId, c.getOwnerUnitId(), c.getConfidentiality(),
                isCaseParticipant(c, principalId), "CAPA case " + c.getCode());
        return c;
    }

    private ImsActionCase requireCase(String externalId) {
        return caseRepository.findByExternalId(externalId)
                .orElseThrow(() -> new ResourceNotFoundException("CAPA case not found"));
    }

    private ActionCaseDTO toDto(ImsActionCase c, Map<Integer, OrgUnitService.OrgUnitDTO> units,
                                Map<Integer, ImsIdentityPort.UserSummary> users, LocalDate today) {
        OrgUnitService.OrgUnitDTO unit = c.getOwnerUnitId() == null ? null : units.get(c.getOwnerUnitId());
        ImsIdentityPort.UserSummary owner = users.get(c.getOwnerUserId());
        boolean overdue = !"CLOSED".equals(c.getStatus()) && !"NO_ACTION_REQUIRED".equals(c.getStatus())
                && c.getDueDate() != null && today.isAfter(c.getDueDate());
        return new ActionCaseDTO(c.getId(), c.getExternalId(), c.getCode(), c.getCaseType(), c.getSeverity(),
                c.getPriority(), c.getTitle(), c.getProblemStatement(), c.getImmediateCorrection(),
                c.getOwnerUnitId(), unit != null ? unit.name() : null, c.getOwnerUserId(),
                owner != null ? owner.displayLabel() : "#" + c.getOwnerUserId(),
                c.getReviewDecision(), c.getReviewNote(), c.isMocRequired(), c.getEffectivenessCriteria(),
                c.getDueDate(), overdue, c.getStatus(), c.getConfidentiality(),
                c.getClosedAt(), c.getVersion(), c.getCreatedAt());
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
}
