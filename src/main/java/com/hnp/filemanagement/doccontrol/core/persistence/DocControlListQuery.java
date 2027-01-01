package com.hnp.filemanagement.doccontrol.core.persistence;

import com.hnp.filemanagement.doccontrol.core.domain.DocControlScopeService;
import com.hnp.filemanagement.doccontrol.core.domain.DocControlSearchKey;
import com.hnp.filemanagement.doccontrol.core.domain.OrgUnitService;
import com.hnp.filemanagement.doccontrol.core.web.DocControlPagination.PageSlice;
import com.hnp.filemanagement.shared.util.SearchKey;
import com.hnp.filemanagement.shared.util.SearchTerms;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One list of IMS records as the database answers it (roadmap 8.24): the reader's scope, the filters, the
 * search, the order and the page in the statement, so that a page costs its own rows and not every unit's.
 *
 * <p>The record's table is {@code r} in every condition. {@link #readableBy} is
 * {@link DocControlScopeService.ReadScope#allows} written as a condition: a new rule there is a new rule here, and
 * {@code DocControlListEquivalenceTest} compares the two over random records and readers. The units go in as one array
 * parameter - they are the organization's units, read already for the page, not a list that grows with records.
 */
public final class DocControlListQuery<E> {

    private final EntityManager entityManager;
    private final Class<E> type;
    private final String from;
    private final List<String> conditions = new ArrayList<>();
    private final Map<String, Object> parameters = new LinkedHashMap<>();

    /** @param from the tables after {@code FROM}, the record's own as {@code r} */
    public DocControlListQuery(EntityManager entityManager, Class<E> type, String from) {
        this.entityManager = entityManager;
        this.type = type;
        this.from = from;
    }

    /** @param participant the condition of having a part in the record; null where a part gives nothing */
    public DocControlListQuery<E> readableBy(DocControlScopeService.ReadScope scope, String participant) {
        if (!scope.everyLevel()) {
            where("r.confidentiality = ANY(:levels)", "levels", scope.levels().toArray(String[]::new));
        }
        if (!scope.everyUnit()) {
            where("(r.owner_unit_id IS NULL OR r.owner_unit_id = ANY(:readableUnits)"
                    + (participant == null ? "" : " OR " + participant) + ")", "readableUnits", ints(scope.units()));
        }
        return this;
    }

    /**
     * The search box: in the code and the title, in the name of the owner unit, and as a code of type or state.
     *
     * @param codeColumns column to the codes it may hold
     * @param also        another condition the term is answered by, or null
     */
    public DocControlListQuery<E> search(String q, Collection<OrgUnitService.OrgUnitDTO> units,
                                  Map<String, Collection<String>> codeColumns, String also) {
        String term = SearchKey.forSearch(q);
        if (term.isEmpty()) {
            return this;
        }
        List<String> any = new ArrayList<>();
        any.add("r.search_key LIKE :term ESCAPE '\\'");
        parameters.put("term", "%" + SearchTerms.escapeLike(term) + "%");
        List<Integer> named = units.stream().filter(unit -> DocControlSearchKey.matches(term, unit.name()))
                .map(OrgUnitService.OrgUnitDTO::id).toList();
        if (!named.isEmpty()) {
            any.add("r.owner_unit_id = ANY(:namedUnits)");
            parameters.put("namedUnits", ints(named));
        }
        codeColumns.forEach((column, known) -> {
            List<String> codes = DocControlSearchKey.codes(term, known);
            if (!codes.isEmpty()) {
                any.add("r." + column + " = ANY(:" + column + "Codes)");
                parameters.put(column + "Codes", codes.toArray(String[]::new));
            }
        });
        if (also != null) {
            any.add(also);
        }
        conditions.add("(" + String.join(" OR ", any) + ")");
        return this;
    }

    public DocControlListQuery<E> where(String condition) {
        conditions.add(condition);
        return this;
    }

    public DocControlListQuery<E> where(String condition, String name, Object value) {
        conditions.add(condition);
        return with(name, value);
    }

    /** A parameter another condition names. */
    public DocControlListQuery<E> with(String name, Object value) {
        parameters.put(name, value);
        return this;
    }

    public long count() {
        return ((Number) figures("count(*)")[0]).longValue();
    }

    /** Several figures of the list in one statement: {@code count(*)}, {@code count(*) FILTER (WHERE ...)}. */
    public Object[] figures(String columns) {
        Object row = bound(entityManager.createNativeQuery("SELECT " + columns + where())).getSingleResult();
        return row instanceof Object[] several ? several : new Object[]{row};
    }

    /** The page asked for - the last one, when there are fewer - of {@code total} rows. */
    public PageSlice<E> page(String order, int page, int size, long total) {
        PageSlice<E> slice = PageSlice.of(page, size, total);
        if (total == 0) {
            return slice;
        }
        return slice.with(rows(bound(entityManager.createNativeQuery("SELECT r.*" + where() + " ORDER BY " + order, type))
                .setFirstResult((slice.page() - 1) * slice.size()).setMaxResults(slice.size())));
    }

    /** Every row - for an export, never for a page. */
    public List<E> all(String order) {
        return rows(bound(entityManager.createNativeQuery("SELECT r.*" + where() + " ORDER BY " + order, type)));
    }

    private String where() {
        return " FROM " + from + (conditions.isEmpty() ? "" : " WHERE " + String.join(" AND ", conditions));
    }

    private Query bound(Query query) {
        parameters.forEach(query::setParameter);
        return query;
    }

    @SuppressWarnings("unchecked")
    private List<E> rows(Query query) {
        return query.getResultList();
    }

    public static Integer[] ints(Collection<Integer> ids) {
        return ids.toArray(Integer[]::new);
    }
}
