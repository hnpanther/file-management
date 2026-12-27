package com.hnp.filemanagement.form;

import com.hnp.filemanagement.form.MetadataForm.Field;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Savepoint;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** The metadata forms' rows (V3.44), read by statement: an upload asks for one every time. */
@Repository
class MetadataFormRepository {

    private static final String FORM = """
            SELECT m.id, m.class_id, c.name AS class_name, c.title AS class_title, m.target, m.mode,
                   f.field_key, f.title, f.field_type, f.required, f.pattern, f.min_value, f.max_value, f.options
            FROM metadata_form m
            JOIN folder_class c ON c.id = m.class_id
            LEFT JOIN metadata_form_field f ON f.form_id = m.id
            """;

    /** The nearest class of the folder or above it, the folder's own the last of its class_path, with a form for files. */
    private static final String NEAREST = """
            WHERE m.id = (SELECT n.id
                          FROM folder o
                          CROSS JOIN LATERAL unnest(string_to_array(btrim(o.class_path, '/'), '/')) WITH ORDINALITY AS a(class_id, at)
                          JOIN metadata_form n ON n.class_id = CAST(a.class_id AS integer) AND n.target = 'FILE' AND n.mode <> 'OFF'
                          WHERE o.id = :folderId AND o.class_path <> '/'
                          ORDER BY a.at DESC
                          LIMIT 1)
            ORDER BY f.position""";

    private final NamedParameterJdbcTemplate jdbc;

    MetadataFormRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** The form the files directly in a folder follow - a "no form" too, as one - or empty. */
    Optional<MetadataForm> ofFilesIn(int folderId) {
        return read(FORM + NEAREST, new MapSqlParameterSource("folderId", folderId)).stream().findFirst();
    }

    /** The form of a folder's own document, or empty. */
    Optional<MetadataForm> ofFolder(int folderId) {
        return read(FORM + """
                WHERE m.target = 'FOLDER' AND m.mode <> 'OFF' AND m.class_id = (SELECT o.class_id FROM folder o WHERE o.id = :folderId)
                ORDER BY f.position""", new MapSqlParameterSource("folderId", folderId)).stream().findFirst();
    }

    Optional<MetadataForm> one(int classId, FormTarget target) {
        return read(FORM + "WHERE m.class_id = :classId AND m.target = :target ORDER BY f.position",
                new MapSqlParameterSource("classId", classId).addValue("target", target.name())).stream().findFirst();
    }

    /** Every form, by its class's title; the file form before the folder form. */
    List<MetadataForm> all() {
        return read(FORM + "ORDER BY c.title, m.class_id, m.target, f.position", new MapSqlParameterSource());
    }

    /** Writes a class's form whole, over the one there was. */
    void save(MetadataForm form, int principalId, Instant now) {
        MapSqlParameterSource row = new MapSqlParameterSource("classId", form.classId()).addValue("target", form.target().name())
                .addValue("mode", form.mode().name()).addValue("by", principalId).addValue("at", Timestamp.from(now));
        // The row is held from here on: two administrators saving one form write one after the other.
        Integer id = jdbc.queryForObject("""
                INSERT INTO metadata_form (class_id, target, mode, created_at, created_by)
                VALUES (:classId, :target, :mode, :at, :by)
                ON CONFLICT ON CONSTRAINT uq_metadata_form_class_target
                    DO UPDATE SET mode = excluded.mode, updated_at = excluded.created_at, updated_by = excluded.created_by
                RETURNING id""", row, Integer.class);
        jdbc.update("DELETE FROM metadata_form_field WHERE form_id = :id", new MapSqlParameterSource("id", id));
        List<MapSqlParameterSource> fields = new ArrayList<>();
        for (Field field : form.fields()) {
            fields.add(new MapSqlParameterSource("id", id).addValue("position", fields.size()).addValue("key", field.key())
                    .addValue("title", field.title()).addValue("type", field.type().name()).addValue("required", field.required())
                    .addValue("pattern", field.pattern()).addValue("min", field.min()).addValue("max", field.max())
                    .addValue("options", field.options().isEmpty() ? null : String.join("\n", field.options())));
        }
        jdbc.batchUpdate("""
                INSERT INTO metadata_form_field (form_id, position, field_key, title, field_type, required, pattern, min_value,
                                                 max_value, options)
                VALUES (:id, :position, :key, :title, :type, :required, :pattern, :min, :max, :options)""",
                fields.toArray(MapSqlParameterSource[]::new));
    }

    boolean delete(int classId, FormTarget target) {
        return jdbc.update("DELETE FROM metadata_form WHERE class_id = :classId AND target = :target",
                new MapSqlParameterSource("classId", classId).addValue("target", target.name())) > 0;
    }

    /**
     * Whether PostgreSQL reads the pattern too, as it is asked later ({@link FormDefectSql}). Behind a savepoint where a
     * transaction is open: a refused pattern is an error of the statement, which would end it.
     */
    boolean understands(String postgresPattern) {
        return Boolean.TRUE.equals(jdbc.getJdbcTemplate().execute((ConnectionCallback<Boolean>) connection -> {
            Savepoint before = connection.getAutoCommit() ? null : connection.setSavepoint();
            try (PreparedStatement asked = connection.prepareStatement("SELECT '' ~ ?")) {
                asked.setString(1, postgresPattern);
                asked.executeQuery().close();
                return true;
            } catch (SQLException refused) {
                if (before != null) {
                    connection.rollback(before);
                }
                return false;
            }
        }));
    }

    private List<MetadataForm> read(String sql, MapSqlParameterSource parameters) {
        Map<Integer, MetadataForm> forms = new LinkedHashMap<>();
        Map<Integer, List<Field>> fields = new LinkedHashMap<>();
        jdbc.query(sql, parameters, rs -> {
            int id = rs.getInt("id");
            if (!forms.containsKey(id)) {
                forms.put(id, new MetadataForm(rs.getInt("class_id"), rs.getString("class_name"), rs.getString("class_title"),
                        FormTarget.valueOf(rs.getString("target")), FormMode.valueOf(rs.getString("mode")), List.of()));
                fields.put(id, new ArrayList<>());
            }
            if (rs.getString("field_key") != null) {
                String options = rs.getString("options");
                fields.get(id).add(new Field(rs.getString("field_key"), rs.getString("title"),
                        FieldType.valueOf(rs.getString("field_type")), rs.getBoolean("required"), rs.getString("pattern"),
                        rs.getString("min_value"), rs.getString("max_value"),
                        options == null ? List.of() : List.of(options.split("\n"))));
            }
        });
        return forms.entrySet().stream().map(entry -> {
            MetadataForm form = entry.getValue();
            return new MetadataForm(form.classId(), form.className(), form.classTitle(), form.target(), form.mode(),
                    fields.get(entry.getKey()));
        }).toList();
    }
}
