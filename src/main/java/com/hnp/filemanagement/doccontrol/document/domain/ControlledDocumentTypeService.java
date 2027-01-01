package com.hnp.filemanagement.doccontrol.document.domain;

import com.hnp.filemanagement.audit.domain.ActionEnum;
import com.hnp.filemanagement.audit.domain.EntityEnum;
import com.hnp.filemanagement.doccontrol.document.persistence.ControlledDocumentRepository;
import com.hnp.filemanagement.doccontrol.document.persistence.ControlledDocumentTypeRepository;
import com.hnp.filemanagement.doccontrol.port.DocControlAuditPort;
import com.hnp.filemanagement.doccontrol.port.DocControlIdentityPort;
import com.hnp.filemanagement.shared.exception.DependencyResourceException;
import com.hnp.filemanagement.shared.exception.DuplicateResourceException;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.shared.exception.ResourceNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Manages configurable Document Control document types and their optional default approval routes
 * (roadmap 8.26 step 2).
 */
@Service
@Transactional(readOnly = true)
public class ControlledDocumentTypeService {

    private static final Pattern PREFIX_PATTERN = Pattern.compile("[A-Z0-9]{2,12}");
    private static final JsonMapper JSON = JsonMapper.builder().build();

    public record RouteStepSpec(int stageNumber, String stageRule, String roleLabel, int approverUserId) {}

    public record DefaultRouteStepDTO(int stageNumber, String stageRule, String roleLabel,
                                      int approverUserId, String approverName, boolean approverActive) {}

    public record DefaultRouteDTO(String approvalMode, List<DefaultRouteStepDTO> steps) {}

    public record DocumentTypeDTO(int id, String codePrefix, String title, int reviewPeriodMonths,
                                  boolean active, String defaultApprovalMode,
                                  List<DefaultRouteStepDTO> defaultRoute, long documentCount) {}

    private final ControlledDocumentTypeRepository typeRepository;
    private final ControlledDocumentRepository documentRepository;
    private final DocControlIdentityPort identityPort;
    private final DocControlAuditPort auditPort;
    private final Clock clock;

    public ControlledDocumentTypeService(ControlledDocumentTypeRepository typeRepository,
                                         ControlledDocumentRepository documentRepository,
                                         DocControlIdentityPort identityPort,
                                         DocControlAuditPort auditPort,
                                         Clock clock) {
        this.typeRepository = typeRepository;
        this.documentRepository = documentRepository;
        this.identityPort = identityPort;
        this.auditPort = auditPort;
        this.clock = clock;
    }

    public List<DocumentTypeDTO> listAll() {
        List<ControlledDocumentType> types = typeRepository.findAllByOrderByActiveDescTitleAsc();
        return toDtos(types);
    }

    public List<DocumentTypeDTO> listActive() {
        List<ControlledDocumentType> types = typeRepository.findByActiveTrueOrderByTitleAsc();
        return toDtos(types);
    }

    public Map<String, String> titleMap() {
        Map<String, String> map = new LinkedHashMap<>();
        for (ControlledDocumentType t : typeRepository.findAllByOrderByActiveDescTitleAsc()) {
            map.put(t.getCodePrefix().toUpperCase(), t.getTitle());
        }
        return map;
    }

    public ControlledDocumentType requireActiveType(String codePrefix) {
        String clean = codePrefix == null ? "" : codePrefix.trim().toUpperCase();
        return typeRepository.findByCodePrefixIgnoreCase(clean)
                .filter(ControlledDocumentType::isActive)
                .orElseThrow(() -> new InvalidDataException(
                        "unknown or inactive document type: " + codePrefix,
                        "docControl.docTypes.error.invalidOrInactive"));
    }

    public Optional<ControlledDocumentType> findByCodePrefix(String codePrefix) {
        if (codePrefix == null || codePrefix.isBlank()) {
            return Optional.empty();
        }
        return typeRepository.findByCodePrefixIgnoreCase(codePrefix.trim().toUpperCase());
    }

    /**
     * Resolves the configured default approval route for a document type, omitting any approvers
     * whose accounts have since been deactivated.
     */
    public Optional<DefaultRouteDTO> defaultRouteFor(String codePrefix) {
        if (codePrefix == null || codePrefix.isBlank()) {
            return Optional.empty();
        }
        return typeRepository.findByCodePrefixIgnoreCase(codePrefix.trim().toUpperCase())
                .map(type -> {
                    List<RouteStepSpec> raw = parseRoute(type.getDefaultRouteJson());
                    if (raw.isEmpty()) {
                        return null;
                    }
                    Set<Integer> userIds = new HashSet<>();
                    raw.forEach(r -> userIds.add(r.approverUserId()));
                    Map<Integer, DocControlIdentityPort.UserSummary> users = identityPort.findUsersById(userIds);
                    List<DefaultRouteStepDTO> activeSteps = raw.stream()
                            .filter(step -> users.containsKey(step.approverUserId()) && users.get(step.approverUserId()).enabled())
                            .sorted(Comparator.comparingInt(RouteStepSpec::stageNumber))
                            .map(step -> {
                                DocControlIdentityPort.UserSummary u = users.get(step.approverUserId());
                                return new DefaultRouteStepDTO(step.stageNumber(), step.stageRule(),
                                        step.roleLabel(), step.approverUserId(), u.displayLabel(), true);
                            })
                            .toList();
                    if (activeSteps.isEmpty()) {
                        return null;
                    }
                    return new DefaultRouteDTO(normalizeMode(type.getDefaultApprovalMode()), activeSteps);
                });
    }

    @Transactional
    public DocumentTypeDTO create(String codePrefix, String title, int reviewPeriodMonths,
                                  String defaultApprovalMode, List<RouteStepSpec> defaultRoute,
                                  int principalId) {
        String prefix = normalizePrefix(codePrefix);
        String cleanTitle = requireTitle(title);
        if (typeRepository.findByCodePrefixIgnoreCase(prefix).isPresent()) {
            throw new DuplicateResourceException("document type prefix already exists: " + prefix);
        }
        int months = validateReviewMonths(reviewPeriodMonths);
        String mode = normalizeMode(defaultApprovalMode);
        String routeJson = validateAndSerializeRoute(defaultRoute);

        Instant now = Instant.now(clock);
        ControlledDocumentType entity = new ControlledDocumentType();
        entity.setCodePrefix(prefix);
        entity.setTitle(cleanTitle);
        entity.setReviewPeriodMonths(months);
        entity.setActive(true);
        entity.setDefaultApprovalMode(mode);
        entity.setDefaultRouteJson(routeJson);
        entity.setCreatedByUserId(principalId);
        entity.setCreatedAt(now);
        entity.setUpdatedByUserId(principalId);
        entity.setUpdatedAt(now);
        typeRepository.save(entity);

        auditPort.record(EntityEnum.ControlledDocumentType, entity.getId(), ActionEnum.CREATE, principalId,
                "CREATE DOCUMENT TYPE", "Create controlled document type " + prefix + " (" + cleanTitle + ")");
        return toDtos(List.of(entity)).getFirst();
    }

    @Transactional
    public DocumentTypeDTO update(int id, String codePrefix, String title, int reviewPeriodMonths,
                                  String defaultApprovalMode, List<RouteStepSpec> defaultRoute,
                                  int principalId) {
        ControlledDocumentType entity = typeRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("document type not found, id=" + id));
        String prefix = normalizePrefix(codePrefix);
        String cleanTitle = requireTitle(title);
        int months = validateReviewMonths(reviewPeriodMonths);
        String mode = normalizeMode(defaultApprovalMode);
        String routeJson = validateAndSerializeRoute(defaultRoute);

        if (!entity.getCodePrefix().equalsIgnoreCase(prefix)) {
            if (documentRepository.countByDocumentTypeIgnoreCase(entity.getCodePrefix()) > 0) {
                throw new InvalidDataException("document type prefix cannot be changed while documents use it",
                        "docControl.docTypes.error.prefixLocked");
            }
            if (typeRepository.findByCodePrefixIgnoreCase(prefix).filter(other -> !other.getId().equals(id)).isPresent()) {
                throw new DuplicateResourceException("document type prefix already exists: " + prefix);
            }
            entity.setCodePrefix(prefix);
        }
        entity.setTitle(cleanTitle);
        entity.setReviewPeriodMonths(months);
        entity.setDefaultApprovalMode(mode);
        entity.setDefaultRouteJson(routeJson);
        entity.setUpdatedByUserId(principalId);
        entity.setUpdatedAt(Instant.now(clock));

        auditPort.record(EntityEnum.ControlledDocumentType, entity.getId(), ActionEnum.UPDATE_VALUES, principalId,
                "UPDATE DOCUMENT TYPE", "Update controlled document type " + entity.getCodePrefix());
        return toDtos(List.of(entity)).getFirst();
    }

    @Transactional
    public DocumentTypeDTO setActive(int id, boolean active, int principalId) {
        ControlledDocumentType entity = typeRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("document type not found, id=" + id));
        entity.setActive(active);
        entity.setUpdatedByUserId(principalId);
        entity.setUpdatedAt(Instant.now(clock));
        auditPort.record(EntityEnum.ControlledDocumentType, entity.getId(), ActionEnum.UPDATE_CHANGE_STATE, principalId,
                "CHANGE DOCUMENT TYPE STATE", "Set document type " + entity.getCodePrefix() + " active=" + active);
        return toDtos(List.of(entity)).getFirst();
    }

    @Transactional
    public void delete(int id, int principalId) {
        ControlledDocumentType entity = typeRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("document type not found, id=" + id));
        if (documentRepository.countByDocumentTypeIgnoreCase(entity.getCodePrefix()) > 0) {
            throw new DependencyResourceException(
                    "document type " + entity.getCodePrefix() + " is used by existing documents; deactivate it instead");
        }
        String prefix = entity.getCodePrefix();
        typeRepository.delete(entity);
        auditPort.record(EntityEnum.ControlledDocumentType, id, ActionEnum.DELETE, principalId,
                "DELETE DOCUMENT TYPE", "Delete unused controlled document type " + prefix);
    }

    private List<DocumentTypeDTO> toDtos(List<ControlledDocumentType> types) {
        if (types.isEmpty()) {
            return List.of();
        }
        Map<Integer, List<RouteStepSpec>> parsedRoutes = new HashMap<>();
        Set<Integer> userIds = new HashSet<>();
        for (ControlledDocumentType t : types) {
            List<RouteStepSpec> route = parseRoute(t.getDefaultRouteJson());
            parsedRoutes.put(t.getId(), route);
            route.forEach(s -> userIds.add(s.approverUserId()));
        }
        Map<Integer, DocControlIdentityPort.UserSummary> users = userIds.isEmpty()
                ? Map.of() : identityPort.findUsersById(userIds);
        Map<String, Long> counts = new HashMap<>();
        for (Object[] row : documentRepository.countGroupedByDocumentType()) {
            if (row[0] != null && row[1] != null) {
                counts.put(row[0].toString().toUpperCase(), ((Number) row[1]).longValue());
            }
        }
        return types.stream().map(t -> {
            List<DefaultRouteStepDTO> routeDtos = parsedRoutes.getOrDefault(t.getId(), List.of()).stream()
                    .sorted(Comparator.comparingInt(RouteStepSpec::stageNumber))
                    .map(s -> {
                        DocControlIdentityPort.UserSummary u = users.get(s.approverUserId());
                        return new DefaultRouteStepDTO(s.stageNumber(), s.stageRule(), s.roleLabel(),
                                s.approverUserId(), u != null ? u.displayLabel() : "#" + s.approverUserId(),
                                u != null && u.enabled());
                    })
                    .toList();
            return new DocumentTypeDTO(
                    t.getId(), t.getCodePrefix(), t.getTitle(), t.getReviewPeriodMonths(),
                    t.isActive(), normalizeMode(t.getDefaultApprovalMode()), routeDtos,
                    counts.getOrDefault(t.getCodePrefix().toUpperCase(), 0L));
        }).toList();
    }

    private String normalizePrefix(String raw) {
        String clean = raw == null ? "" : raw.trim().toUpperCase();
        if (!PREFIX_PATTERN.matcher(clean).matches()) {
            throw new InvalidDataException("document type prefix must be 2 to 12 uppercase letters or digits",
                    "docControl.docTypes.error.invalidPrefix");
        }
        return clean;
    }

    private String requireTitle(String raw) {
        if (raw == null || raw.isBlank() || raw.trim().length() > 200) {
            throw new InvalidDataException("document type title is required", "docControl.error.requiredField");
        }
        return raw.trim();
    }

    private int validateReviewMonths(int months) {
        if (months < 1 || months > 120) {
            throw new InvalidDataException("review period must be between 1 and 120 months", "docControl.error.invalidNumber");
        }
        return months;
    }

    private static String normalizeMode(String mode) {
        return "PARALLEL".equalsIgnoreCase(mode) ? "PARALLEL" : "SEQUENTIAL";
    }

    private String validateAndSerializeRoute(List<RouteStepSpec> route) {
        if (route == null || route.isEmpty()) {
            return null;
        }
        Set<Integer> seenApprovers = new HashSet<>();
        Map<Integer, String> stageRules = new HashMap<>();
        List<RouteStepSpec> cleaned = new ArrayList<>();
        for (RouteStepSpec spec : route) {
            if (spec == null || spec.approverUserId() <= 0) {
                continue;
            }
            DocControlIdentityPort.UserSummary user = identityPort.requireUser(spec.approverUserId());
            if (!user.enabled()) {
                throw new InvalidDataException("approver user is inactive: id=" + spec.approverUserId(),
                        "docControl.error.inactiveApprover");
            }
            if (!seenApprovers.add(spec.approverUserId())) {
                throw new InvalidDataException("duplicate approver in default route: id=" + spec.approverUserId(),
                        "docControl.error.invalidStage");
            }
            int stage = Math.max(1, Math.min(spec.stageNumber(), 20));
            String rule = "ANY".equalsIgnoreCase(spec.stageRule()) ? "ANY" : "ALL";
            String existingRule = stageRules.putIfAbsent(stage, rule);
            if (existingRule != null && !existingRule.equals(rule)) {
                throw new InvalidDataException("conflicting rules on default route stage " + stage,
                        "docControl.error.invalidStage");
            }
            String role = (spec.roleLabel() == null || spec.roleLabel().isBlank())
                    ? "تأییدکننده" : spec.roleLabel().trim();
            cleaned.add(new RouteStepSpec(stage, rule, role, spec.approverUserId()));
        }
        if (cleaned.isEmpty()) {
            return null;
        }
        cleaned.sort(Comparator.comparingInt(RouteStepSpec::stageNumber));
        ArrayNode arr = JSON.createArrayNode();
        for (RouteStepSpec s : cleaned) {
            ObjectNode obj = JSON.createObjectNode();
            obj.put("stageNumber", s.stageNumber());
            obj.put("stageRule", s.stageRule());
            obj.put("roleLabel", s.roleLabel());
            obj.put("approverUserId", s.approverUserId());
            arr.add(obj);
        }
        return JSON.writeValueAsString(arr);
    }

    private static List<RouteStepSpec> parseRoute(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            JsonNode arr = JSON.readTree(json);
            if (!arr.isArray()) {
                return List.of();
            }
            List<RouteStepSpec> list = new ArrayList<>();
            for (JsonNode n : arr) {
                int uid = n.path("approverUserId").asInt(0);
                if (uid <= 0) {
                    continue;
                }
                int stage = Math.max(1, n.path("stageNumber").asInt(1));
                String rule = "ANY".equalsIgnoreCase(n.path("stageRule").asString("ALL")) ? "ANY" : "ALL";
                String role = n.path("roleLabel").asString("");
                list.add(new RouteStepSpec(stage, rule, role, uid));
            }
            return list;
        } catch (Exception e) {
            return List.of();
        }
    }
}
