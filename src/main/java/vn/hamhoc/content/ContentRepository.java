package vn.hamhoc.content;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import java.util.UUID;

import static vn.hamhoc.content.ContentImportValidator.optional;
import static vn.hamhoc.content.ContentImportValidator.strings;
import static vn.hamhoc.content.ContentImportValidator.value;

@Repository
class ContentRepository {

    private final JdbcTemplate jdbc;

    ContentRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    Optional<UUID> lockCourse(String code) {
        return jdbc.query("select id from courses where code = ? for update", (rs, row) -> rs.getObject(1, UUID.class),
                code).stream().findFirst();
    }

    void lockCourse(UUID id) {
        jdbc.queryForObject("select id from courses where id = ? for update", UUID.class, id);
    }

    Map<String, UUID> levels(UUID course) {
        var levels = new HashMap<String, UUID>();
        jdbc.query("select code, id from levels where course_id = ?",
                rs -> { levels.put(rs.getString(1), rs.getObject(2, UUID.class)); }, course);
        return levels;
    }

    Map<String, String> exerciseSchemas() {
        var schemas = new HashMap<String, String>();
        jdbc.query("select code, payload_schema::text from exercise_types",
                rs -> { schemas.put(rs.getString(1), rs.getString(2)); });
        return schemas;
    }

    Optional<String> mediaKind(String key) {
        return jdbc.queryForList("select kind from media_assets where key = ?", String.class, key)
                .stream().findFirst();
    }

    void saveMedia(String key, String kind, JsonNode credit) {
        jdbc.update("""
                insert into media_assets (key, kind, source, license, author, url) values (?, ?, ?, ?, ?, ?)
                on conflict (key) do update set source = excluded.source, license = excluded.license,
                    author = excluded.author, url = excluded.url
                """, key, kind, value(credit, "source"), value(credit, "license"),
                optional(credit, "author"), optional(credit, "url"));
    }

    UUID saveUnit(UUID level, JsonNode unit) {
        return id("""
                insert into units (level_id, code, title, pass_percent, sort, manifest)
                values (?, ?, ?, ?, ?, cast(? as jsonb))
                on conflict (code) do update set title = excluded.title, pass_percent = excluded.pass_percent,
                    sort = excluded.sort, manifest = excluded.manifest
                returning id
                """, level, value(unit, "id"), title(unit), unit.path("pass_percent").asInt(),
                unit.path("unit").asInt(), unit.toString());
    }

    Saved saveSense(UUID course, UUID level, JsonNode sense) {
        String code = value(sense, "id");
        var existing = existing("senses", code, sense);
        if (existing.isPresent() && existing.get().unchanged()) {
            return new Saved(existing.get().id(), Change.UNCHANGED);
        }
        UUID lexeme = id("""
                insert into lexemes (course_id, term) values (?, ?)
                on conflict (course_id, term) do update set term = excluded.term returning id
                """, course, value(sense, "term"));
        UUID senseId = id("""
                insert into senses (lexeme_id, code, reading, pos, hanviet, hanja, level_id, image_key, audio_key,
                                    import_document)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, cast(? as jsonb))
                on conflict (code) do update set lexeme_id = excluded.lexeme_id, reading = excluded.reading,
                    pos = excluded.pos, hanviet = excluded.hanviet, hanja = excluded.hanja,
                    level_id = excluded.level_id, image_key = excluded.image_key, audio_key = excluded.audio_key,
                    import_document = excluded.import_document
                returning id
                """, lexeme, code, value(sense, "reading"), value(sense, "pos"), optional(sense, "hanviet"),
                optional(sense, "hanja"), level, optional(sense, "image"), audioKey(sense), sense.toString());

        jdbc.update("delete from sense_translations where sense_id = ?", senseId);
        sense.path("meaning").fields().forEachRemaining(entry -> jdbc.update("""
                insert into sense_translations (sense_id, lang, meaning, note) values (?, ?, ?, ?)
                """, senseId, entry.getKey(), entry.getValue().asText(),
                optional(sense.path("note"), entry.getKey())));
        int sort = 0;
        for (var example : sense.path("examples")) {
            UUID exampleId = id("""
                    insert into examples (sense_id, text, reading, audio_key, sort) values (?, ?, ?, ?, ?)
                    on conflict (sense_id, sort) do update set text = excluded.text, reading = excluded.reading,
                        audio_key = excluded.audio_key returning id
                    """, senseId, value(example, "text"), optional(example, "reading"), audioKey(example), ++sort);
            jdbc.update("delete from example_translations where example_id = ?", exampleId);
            example.path("translation").fields().forEachRemaining(entry -> jdbc.update("""
                    insert into example_translations (example_id, lang, text) values (?, ?, ?)
                    """, exampleId, entry.getKey(), entry.getValue().asText()));
        }
        jdbc.update("delete from examples where sense_id = ? and sort > ?", senseId, sort);
        jdbc.update("delete from sense_topics where sense_id = ?", senseId);
        for (String topic : strings(sense.path("topics"))) {
            UUID topicId = id("""
                    insert into topics (course_id, code, title, sort) values (?, ?, ?, 0)
                    on conflict (course_id, code) do update set code = excluded.code returning id
                    """, course, topic, topic);
            jdbc.update("insert into sense_topics (sense_id, topic_id) values (?, ?)", senseId, topicId);
        }
        return new Saved(senseId, existing.isEmpty() ? Change.NEW : Change.UPDATED);
    }

    Saved saveSymbol(UUID course, JsonNode symbol) {
        var existing = existing("symbols", value(symbol, "id"), symbol);
        if (existing.isPresent() && existing.get().unchanged()) {
            return new Saved(existing.get().id(), Change.UNCHANGED);
        }
        UUID symbolId = id("""
                insert into symbols (course_id, code, symbol, kind, reading, hint, stroke_asset, audio_key,
                                     import_document)
                values (?, ?, ?, ?, ?, cast(? as jsonb), ?, ?, cast(? as jsonb))
                on conflict (code) do update set symbol = excluded.symbol, kind = excluded.kind,
                    reading = excluded.reading, hint = excluded.hint, stroke_asset = excluded.stroke_asset,
                    audio_key = excluded.audio_key, import_document = excluded.import_document
                returning id
                """, course, value(symbol, "id"), value(symbol, "symbol"), value(symbol, "kind"),
                value(symbol, "reading"), symbol.path("sound_hint").toString(),
                optional(symbol, "stroke_asset"), audioKey(symbol), symbol.toString());
        return new Saved(symbolId, existing.isEmpty() ? Change.NEW : Change.UPDATED);
    }

    SavedLesson saveLesson(UUID unit, JsonNode lesson) {
        var existing = jdbc.query("""
                select l.id, l.version, v.document = cast(? as jsonb)
                from lessons l join lesson_versions v on v.lesson_id = l.id and v.version = l.version
                where l.code = ?
                """, (rs, row) -> new ExistingLesson(rs.getObject(1, UUID.class), rs.getInt(2), rs.getBoolean(3)),
                lesson.toString(), value(lesson, "id")).stream().findFirst();
        if (existing.isPresent() && existing.get().unchanged()) {
            var row = existing.get();
            return new SavedLesson(row.id(), row.version(), Change.UNCHANGED);
        }
        return jdbc.queryForObject("""
                insert into lessons (unit_id, code, kind, title, est_minutes, status, version, sort)
                values (?, ?, ?, ?, ?, 'active', 1, ?)
                on conflict (code) do update set kind = excluded.kind, title = excluded.title,
                    est_minutes = excluded.est_minutes, version = lessons.version + 1,
                    sort = excluded.sort
                returning id, version
                """, (rs, row) -> new SavedLesson(rs.getObject(1, UUID.class), rs.getInt(2),
                        existing.isEmpty() ? Change.NEW : Change.UPDATED),
                unit, value(lesson, "id"), value(lesson, "kind"), title(lesson),
                lesson.path("estimated_minutes").asInt(), lesson.path("order").asInt());
    }

    void appendLessonVersion(SavedLesson saved, JsonNode lesson, Map<String, UUID> senses,
                             Map<String, UUID> symbols, UUID admin) {
        UUID lessonId = saved.id();
        int version = saved.version();
        jdbc.update("""
                insert into lesson_versions (lesson_id, version, document, created_by, created_at)
                values (?, ?, cast(? as jsonb), ?, now())
                """, lessonId, version, lesson.toString(), admin);
        for (String ref : strings(lesson.path("introduces"))) {
            jdbc.update("""
                    insert into lesson_new_items (lesson_id, lesson_version, sense_id, symbol_id)
                    values (?, ?, ?, ?)
                    """, lessonId, version, senses.get(ref), symbols.get(ref));
        }
        int sort = 0;
        for (var exercise : lesson.path("exercises")) {
            var payload = (ObjectNode) exercise.deepCopy();
            payload.remove(List.of("id", "type"));
            UUID exerciseId = id("""
                    insert into exercises (lesson_id, lesson_version, type, key, payload, sort)
                    values (?, ?, ?, ?, cast(? as jsonb), ?) returning id
                    """, lessonId, version, value(exercise, "type"), value(exercise, "id"), payload.toString(), ++sort);
            var refs = new LinkedHashSet<>(strings(exercise.path("practices")));
            for (String ref : refs) {
                jdbc.update("insert into exercise_targets (exercise_id, sense_id, symbol_id) values (?, ?, ?)",
                        exerciseId, senses.get(ref), symbols.get(ref));
            }
        }
    }

    Draft draft(UUID course, UUID admin) {
        return jdbc.query("select id, version from content_releases where course_id = ? and status = 'draft'",
                (rs, row) -> new Draft(rs.getObject(1, UUID.class), rs.getInt(2)), course)
                .stream().findFirst().orElseGet(() -> jdbc.queryForObject("""
                        insert into content_releases (course_id, version, status, created_by)
                        select ?, coalesce(max(version), 0) + 1, 'draft', ?
                        from content_releases where course_id = ? returning id, version
                        """, (rs, row) -> new Draft(rs.getObject(1, UUID.class), rs.getInt(2)), course, admin, course));
    }

    void includeLesson(UUID release, SavedLesson lesson) {
        jdbc.update("""
                insert into release_lessons (release_id, lesson_id, lesson_version) values (?, ?, ?)
                on conflict (release_id, lesson_id) do update set lesson_version = excluded.lesson_version
                """, release, lesson.id(), lesson.version());
    }

    Optional<Release> release(UUID id) {
        return releases("where r.id = ?", id).stream().findFirst();
    }

    List<Release> releases() {
        return releases("order by c.sort, r.version desc");
    }

    private List<Release> releases(String filter, Object... args) {
        return jdbc.query("""
                select r.id, r.course_id, c.code, r.version, r.status, r.created_by, r.published_by, r.published_at,
                    (select count(*) from release_lessons rl where rl.release_id = r.id) as lesson_count
                from content_releases r join courses c on c.id = r.course_id
                """ + filter, (rs, row) -> new Release(rs.getObject("id", UUID.class),
                rs.getObject("course_id", UUID.class), rs.getString("code"), rs.getInt("version"),
                rs.getString("status"), rs.getObject("created_by", UUID.class),
                rs.getObject("published_by", UUID.class),
                rs.getObject("published_at", java.time.OffsetDateTime.class), rs.getInt("lesson_count")), args);
    }

    int publishLessons(UUID release) {
        return jdbc.update("""
                update lessons l set published_version = rl.lesson_version
                from release_lessons rl join lesson_versions v
                    on v.lesson_id = rl.lesson_id and v.version = rl.lesson_version
                where rl.release_id = ? and rl.lesson_id = l.id
                """, release);
    }

    void publish(UUID release, UUID admin, java.time.OffsetDateTime now) {
        jdbc.update("update content_releases set status = 'published', published_by = ?, published_at = ? where id = ?",
                admin, now, release);
    }

    boolean isLatestPublished(Release release) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                select not exists (
                    select from content_releases
                    where course_id = ? and status = 'published' and version > ?
                )
                """, Boolean.class, release.courseId(), release.version()));
    }

    void rollback(Release release) {
        jdbc.update("""
                update lessons l
                set published_version = (
                    select prior_lesson.lesson_version
                    from release_lessons prior_lesson
                    join content_releases prior on prior.id = prior_lesson.release_id
                    where prior_lesson.lesson_id = l.id and prior.course_id = ?
                        and prior.status = 'published' and prior.version < ?
                    order by prior.version desc limit 1
                )
                from release_lessons affected
                where affected.release_id = ? and affected.lesson_id = l.id
                """, release.courseId(), release.version(), release.id());
        jdbc.update("update content_releases set status = 'rolled_back' where id = ?", release.id());
    }

    private Optional<Existing> existing(String table, String code, JsonNode document) {
        // The table name is a fixed repository constant at both call sites.
        return jdbc.query("select id, import_document = cast(? as jsonb) from " + table + " where code = ?",
                (rs, row) -> new Existing(rs.getObject(1, UUID.class), rs.getBoolean(2)),
                document.toString(), code).stream().findFirst();
    }

    private UUID id(String sql, Object... args) {
        return jdbc.queryForObject(sql, UUID.class, args);
    }

    private static String audioKey(JsonNode node) {
        return optional(node.path("audio"), "key");
    }

    private static String title(JsonNode node) {
        return value(node.path("title"), "vi");
    }

    enum Change { NEW, UPDATED, UNCHANGED }
    record Existing(UUID id, boolean unchanged) {}
    record ExistingLesson(UUID id, int version, boolean unchanged) {}
    record Saved(UUID id, Change change) {}
    record SavedLesson(UUID id, int version, Change change) {}
    record Draft(UUID id, int version) {}
    record Release(UUID id, UUID courseId, String courseCode, int version, String status, UUID createdBy,
                   UUID publishedBy, java.time.OffsetDateTime publishedAt, int lessonCount) {}
}
