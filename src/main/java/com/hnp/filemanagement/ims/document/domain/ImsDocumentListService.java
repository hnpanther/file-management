package com.hnp.filemanagement.ims.document.domain;

import com.hnp.filemanagement.ims.core.domain.ImsScopeService;
import com.hnp.filemanagement.ims.core.domain.OrgUnitService;
import com.hnp.filemanagement.ims.core.persistence.ImsListQuery;
import com.hnp.filemanagement.ims.core.web.ImsPagination.PageSlice;
import com.hnp.filemanagement.ims.document.domain.ImsControlledDocumentService.ControlledDocumentDTO;
import com.hnp.filemanagement.ims.document.persistence.ImsDocumentRevisionRepository;
import com.hnp.filemanagement.ims.port.ImsIdentityPort;
import jakarta.persistence.EntityManager;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The controlled documents a person may see, a page at a time (roadmap 8.24): the list of every document with
 * its states, and the library of those in force. Both answer their scope, filters, search, order and page in
 * the database ({@link ImsListQuery}); an export asks the same queries for every row.
 */
@Service
@Transactional(readOnly = true)
public class ImsDocumentListService {

    /** What a list is narrowed to; a null or a blank narrows nothing. */
    public record Filter(String q, String status, Integer unitId, String documentType) {

        public static final Filter NONE = new Filter(null, null, null, null);

        private Filter in(String otherStatus) {
            return new Filter(q, otherStatus, unitId, documentType);
        }
    }

    /** How many documents answer the filter in each state, whichever state is being shown. */
    public record Counts(long all, long active, long draft, long obsolete) {

        long of(String status) {
            return switch (clean(status)) {
                case "" -> all;
                case "ACTIVE" -> active;
                case "DRAFT" -> draft;
                case "OBSOLETE" -> obsolete;
                default -> 0;
            };
        }
    }

    public record DocumentPage(PageSlice<ControlledDocumentDTO> slice, Counts counts) {}

    private static final Map<String, Collection<String>> CODES = Map.of(
            "document_type", ImsControlledDocumentService.VALID_TYPES,
            "status", List.of("ACTIVE", "DRAFT", "OBSOLETE"));

    private static final String DOCUMENTS = "ims_controlled_document r";
    private static final String IN_FORCE = DOCUMENTS
            + " JOIN ims_document_revision e ON e.document_id = r.id AND e.status = 'EFFECTIVE'";

    private final EntityManager entityManager;
    private final ImsScopeService scopeService;
    private final OrgUnitService orgUnitService;
    private final ImsIdentityPort identityPort;
    private final ImsDocumentRevisionRepository revisionRepository;

    public ImsDocumentListService(EntityManager entityManager, ImsScopeService scopeService,
                                  OrgUnitService orgUnitService, ImsIdentityPort identityPort,
                                  ImsDocumentRevisionRepository revisionRepository) {
        this.entityManager = entityManager;
        this.scopeService = scopeService;
        this.orgUnitService = orgUnitService;
        this.identityPort = identityPort;
        this.revisionRepository = revisionRepository;
    }

    /** The documents of the person's units, those they registered, and all of them for who manages documents. */
    public DocumentPage page(int principalId, Filter filter, ImsDocumentOrder order, int page, int size) {
        var units = orgUnitService.mapAll();
        Counts counts = counts(principalId, filter, units);
        var slice = documents(principalId, filter, units)
                .page(order.byRegistration(), page, size, counts.of(filter.status()));
        return new DocumentPage(slice.with(shown(slice.items(), units)), counts);
    }

    public List<ControlledDocumentDTO> all(int principalId, Filter filter, ImsDocumentOrder order) {
        var units = orgUnitService.mapAll();
        return shown(documents(principalId, filter, units).all(order.byRegistration()), units);
    }

    public Counts counts(int principalId, Filter filter) {
        return counts(principalId, filter, orgUnitService.mapAll());
    }

    /** The documents in force of the units the person may see; having a part in one gives nothing here. */
    public PageSlice<ControlledDocumentDTO> approvedPage(int principalId, Filter filter, ImsDocumentOrder order,
                                                         int page, int size) {
        var units = orgUnitService.mapAll();
        var query = approved(principalId, filter, units);
        var slice = query.page(order.byEffect(), page, size, query.count());
        return slice.with(shown(slice.items(), units));
    }

    public List<ControlledDocumentDTO> allApproved(int principalId, Filter filter, ImsDocumentOrder order) {
        var units = orgUnitService.mapAll();
        return shown(approved(principalId, filter, units).all(order.byEffect()), units);
    }

    private Counts counts(int principalId, Filter filter, Map<Integer, OrgUnitService.OrgUnitDTO> units) {
        Object[] row = documents(principalId, filter.in(null), units).figures("""
                count(*), count(*) FILTER (WHERE r.status = 'ACTIVE'),
                count(*) FILTER (WHERE r.status = 'DRAFT'), count(*) FILTER (WHERE r.status = 'OBSOLETE')""");
        return new Counts(((Number) row[0]).longValue(), ((Number) row[1]).longValue(),
                ((Number) row[2]).longValue(), ((Number) row[3]).longValue());
    }

    private ImsListQuery<ImsControlledDocument> documents(int principalId, Filter filter,
                                                          Map<Integer, OrgUnitService.OrgUnitDTO> units) {
        boolean coordinator = ImsControlledDocumentService.isDocumentCoordinator(identityPort, principalId);
        var query = new ImsListQuery<>(entityManager, ImsControlledDocument.class, DOCUMENTS)
                .readableBy(scopeService.readScope(principalId, units.values()),
                        coordinator ? "TRUE" : "r.created_by_user_id = " + principalId);
        return narrowed(query, filter, units);
    }

    private ImsListQuery<ImsControlledDocument> approved(int principalId, Filter filter,
                                                         Map<Integer, OrgUnitService.OrgUnitDTO> units) {
        var query = new ImsListQuery<>(entityManager, ImsControlledDocument.class, IN_FORCE)
                .readableBy(scopeService.readScope(principalId, units.values()), null);
        return narrowed(query, filter.in("ACTIVE"), units);
    }

    private static ImsListQuery<ImsControlledDocument> narrowed(ImsListQuery<ImsControlledDocument> query, Filter filter,
                                                                Map<Integer, OrgUnitService.OrgUnitDTO> units) {
        if (!clean(filter.status()).isEmpty()) {
            query.where("r.status = :status", "status", clean(filter.status()));
        }
        if (!clean(filter.documentType()).isEmpty()) {
            query.where("r.document_type = :documentType", "documentType", clean(filter.documentType()));
        }
        if (filter.unitId() != null) {
            query.where("r.owner_unit_id = :unitId", "unitId", filter.unitId());
        }
        return query.search(filter.q(), units.values(), CODES, null);
    }

    private List<ControlledDocumentDTO> shown(List<ImsControlledDocument> rows,
                                              Map<Integer, OrgUnitService.OrgUnitDTO> units) {
        if (rows.isEmpty()) {
            return List.of();
        }
        Map<Integer, ImsDocumentRevision> effective = revisionRepository.findEffectiveOf(
                        ImsListQuery.ints(rows.stream().map(ImsControlledDocument::getId).toList())).stream()
                .collect(Collectors.toMap(ImsDocumentRevision::getDocumentId, Function.identity()));
        return rows.stream().map(d -> ControlledDocumentDTO.of(d, units, null, effective.get(d.getId()))).toList();
    }

    private static String clean(String code) {
        return code == null ? "" : code.trim().toUpperCase(Locale.ROOT);
    }
}
