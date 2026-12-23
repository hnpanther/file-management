package com.hnp.filemanagement.ims.lists;

import com.hnp.filemanagement.identity.domain.FixedRole;
import com.hnp.filemanagement.identity.domain.Permission;
import com.hnp.filemanagement.identity.domain.PermissionEnum;
import com.hnp.filemanagement.identity.domain.Role;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.PermissionRepository;
import com.hnp.filemanagement.identity.persistence.RoleRepository;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.ims.core.domain.OrgUnitService;
import com.hnp.filemanagement.support.TestData;
import jakarta.persistence.EntityManager;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Many IMS records of every unit, level and state, for the tests of the lists. */
@TestComponent
class ImsListData {

    @Autowired private UserRepository users;
    @Autowired private RoleRepository roles;
    @Autowired private PermissionRepository permissions;
    @Autowired private OrgUnitService units;
    @Autowired private EntityManager entityManager;
    @Autowired private JdbcTemplate jdbc;

    /** {@code unitReader} belongs to one unit of forty and is granted one top unit with what is below it. */
    record World(int admin, int unitReader, List<Integer> units) {
    }

    World create(int documents, int cases, int programmes) {
        int seq = TestData.nextSequence();
        Role adminRole = roles.findByRoleNameIgnoreCase(FixedRole.ADMIN.roleName())
                .orElseGet(() -> roles.save(TestData.role(FixedRole.ADMIN.roleName())));
        int admin = person(adminRole, null);
        List<Integer> all = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            int top = units.create("T" + seq + i, "معاونت " + i, null, admin).id();
            all.add(top);
            for (int j = 0; j < 4; j++) {
                all.add(units.create("U" + seq + i + j, "واحد " + i + " " + j, top, admin).id());
            }
        }
        Role reader = role("READER_" + seq, Set.of(PermissionEnum.IMS_DOCUMENT_PAGE, PermissionEnum.IMS_CAPA_PAGE,
                PermissionEnum.IMS_AUDIT_PAGE));
        int unitReader = person(reader, all.get(1));
        units.addGrant(reader.getId(), all.get(10), true, "READ", admin);
        entityManager.flush();
        documents(documents, all, admin);
        cases(cases, all, admin);
        programmes(programmes, all, admin);
        jdbc.execute("ANALYZE ims_controlled_document");
        jdbc.execute("ANALYZE ims_document_revision");
        jdbc.execute("ANALYZE ims_action_case");
        entityManager.clear();
        return new World(admin, unitReader, all);
    }

    int person(Role role, Integer unit) {
        User user = TestData.user();
        user.setEnabled(1);
        user.setOrgUnitId(unit);
        user.getRoles().add(role);
        return users.saveAndFlush(user).getId();
    }

    Role role(String name, Set<PermissionEnum> wanted) {
        Role role = new Role();
        role.setRoleName(name);
        Set<Permission> held = new HashSet<>();
        for (PermissionEnum permission : wanted) {
            held.add(permissions.findByPermissionName(permission).orElseGet(() -> {
                Permission created = new Permission();
                created.setPermissionName(permission);
                return permissions.save(created);
            }));
        }
        role.setPermissions(held);
        return roles.save(role);
    }

    private void documents(int count, List<Integer> all, int by) {
        Integer[] ids = all.toArray(Integer[]::new);
        int first = max("ims_controlled_document");
        jdbc.update("""
                INSERT INTO ims_controlled_document (external_id, code, document_type, title, owner_unit_id, status,
                                                     confidentiality, created_by_user_id, created_at, search_key)
                SELECT gen_random_uuid()::text, 'PR-' || g, (ARRAY['PR','WI','FR','PL'])[1 + g % 4], t.title,
                       CASE WHEN g % 50 = 0 THEN NULL ELSE (?::int[])[1 + g % ?] END,
                       (ARRAY['ACTIVE','ACTIVE','ACTIVE','DRAFT','OBSOLETE'])[1 + (g / 7) % 5],
                       (ARRAY['ORDINARY','ORDINARY','ORDINARY','ORDINARY','CONFIDENTIAL','HIGHLY_CONFIDENTIAL'])[1 + (g / 11) % 6],
                       ?, now() - make_interval(hours => (g * 7919) % 40000), 'PR-' || g || E'\\n' || replace(t.title, ' ', '')
                FROM generate_series(?, ?) g CROSS JOIN LATERAL (SELECT (ARRAY['دستورالعمل کمپرسور ', 'روش اجرایی خرید ',
                       'فرم بازرسی ', 'خط مشی ایمنی '])[1 + (g / 3) % 4] || g AS title) t""",
                ids, ids.length, by, first + 1, first + count);
        jdbc.update("""
                INSERT INTO ims_document_revision (external_id, document_id, revision_number, revision_label, status,
                                                   effective_from, created_by_user_id, created_at)
                SELECT gen_random_uuid()::text, d.id, v, 'Rev-0' || v,
                       CASE WHEN v = 1 AND d.status = 'ACTIVE' THEN 'SUPERSEDED' WHEN d.status = 'ACTIVE' THEN 'EFFECTIVE'
                            WHEN d.status = 'DRAFT' THEN 'DRAFT' ELSE 'OBSOLETE' END,
                       CASE WHEN d.status = 'DRAFT' OR d.id % 97 = 0 THEN NULL ELSE d.created_at::date + v END, ?, d.created_at
                FROM ims_controlled_document d CROSS JOIN generate_series(1, 2) v WHERE d.id > ? AND d.created_by_user_id = ?""",
                by, first, by);
    }

    private void cases(int count, List<Integer> all, int by) {
        Integer[] ids = all.toArray(Integer[]::new);
        int first = max("ims_action_case");
        jdbc.update("""
                INSERT INTO ims_action_case (external_id, code, case_type, severity, priority, title, problem_statement,
                                             owner_unit_id, owner_user_id, due_date, status, confidentiality,
                                             created_by_user_id, created_at, search_key)
                SELECT gen_random_uuid()::text, 'CAPA-' || g, 'NONCONFORMITY', 'MIN', 'MEDIUM', 'عدم انطباق ' || g, repeat('شرح ', 60),
                       CASE WHEN g % 50 = 0 THEN NULL ELSE (?::int[])[1 + g % ?] END, ?,
                       CASE WHEN g % 3 = 0 THEN NULL ELSE current_date + (g % 100) - 50 END,
                       (ARRAY['DRAFT','SUBMITTED','IN_PROGRESS','CLOSED','NO_ACTION_REQUIRED'])[1 + (g / 7) % 5],
                       (ARRAY['ORDINARY','ORDINARY','CONFIDENTIAL'])[1 + (g / 11) % 3], ?,
                       now() - make_interval(hours => (g * 7919) % 40000), 'CAPA-' || g || E'\\nعدمانطباق' || g
                FROM generate_series(?, ?) g""", ids, ids.length, by, by, first + 1, first + count);
    }

    private void programmes(int count, List<Integer> all, int by) {
        Integer[] ids = all.toArray(Integer[]::new);
        int first = max("ims_audit_programme");
        jdbc.update("""
                INSERT INTO ims_audit_programme (external_id, code, jalali_year, audit_type, title, owner_unit_id,
                                                 coordinator_user_id, status, confidentiality, created_by_user_id, created_at,
                                                 search_key)
                SELECT gen_random_uuid()::text, 'AP-' || g, 1400 + g % 6, 'INTERNAL', 'برنامه ممیزی ' || g,
                       (?::int[])[1 + g % ?], ?, 'DRAFT', 'ORDINARY', ?, now(), 'AP-' || g || E'\\nبرنامهممیزی' || g
                FROM generate_series(?, ?) g""", ids, ids.length, by, by, first + 1, first + count);
    }

    /** Rows are numbered after those there: a test may make two worlds, and another test's rows stay apart. */
    private int max(String table) {
        return jdbc.queryForObject("SELECT coalesce(max(id), 0) FROM " + table, Integer.class);
    }
}
