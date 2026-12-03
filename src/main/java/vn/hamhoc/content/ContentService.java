package vn.hamhoc.content;

import com.fasterxml.jackson.databind.JsonNode;
import com.networknt.schema.JsonSchema;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionalEventListener;
import vn.hamhoc.common.error.ApiException;
import vn.hamhoc.common.error.ErrorCode;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static vn.hamhoc.content.ContentImportValidator.failIfInvalid;
import static vn.hamhoc.content.ContentImportValidator.issue;
import static vn.hamhoc.content.ContentImportValidator.unitCode;
import static vn.hamhoc.content.ContentImportValidator.value;

@Service
class ContentService {

    private final ContentRepository repository;
    private final ContentImportValidator validator;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    ContentService(ContentRepository repository, ContentImportValidator validator,
                   ApplicationEventPublisher events, Clock clock) {
        this.repository = repository;
        this.validator = validator;
        this.events = events;
        this.clock = clock;
    }

    @Transactional
    public ImportSummary importContent(List<ContentImportValidator.Upload> uploads, UUID admin) {
        var pack = validator.validate(uploads);
        UUID course = repository.lockCourse(pack.course()).orElseThrow(() ->
                new ContentImportValidator.InvalidContent(List.of(new ContentImportValidator.Issue(
                        pack.lexicon().file(), "", "Khóa học chưa được cấu hình: " + pack.course()))));
        var levels = repository.levels(course);
        var media = validateCatalog(pack, levels);
        media.forEach((key, asset) -> repository.saveMedia(key, asset.kind(), asset.credit()));

        var senseCount = new Counts();
        var symbolCount = new Counts();
        var lessonCount = new Counts();
        var senses = new HashMap<String, UUID>();
        var symbols = new HashMap<String, UUID>();
        for (var sense : pack.lexicon().data().path("senses")) {
            var saved = repository.saveSense(course, levels.get(value(sense, "level")), sense);
            senseCount.add(saved.change());
            senses.put(value(sense, "id"), saved.id());
        }
        for (var symbol : pack.lexicon().data().path("symbols")) {
            var saved = repository.saveSymbol(course, symbol);
            symbolCount.add(saved.change());
            symbols.put(value(symbol, "id"), saved.id());
        }
        var units = new HashMap<String, UUID>();
        pack.units().forEach((code, doc) ->
                units.put(code, repository.saveUnit(levels.get(value(doc.data(), "level")), doc.data())));

        var draft = repository.draft(course, admin);
        for (var doc : pack.lessons().values()) {
            var tree = doc.data();
            var saved = repository.saveLesson(units.get(unitCode(tree)), tree);
            lessonCount.add(saved.change());
            if (saved.change() != ContentRepository.Change.UNCHANGED) {
                repository.appendLessonVersion(saved, tree, senses, symbols, admin);
                repository.includeLesson(draft.id(), saved);
            }
        }
        var summary = new ImportSummary(lessonCount.created(), lessonCount.updated(), senseCount.created(),
                senseCount.updated(), symbolCount.created(), symbolCount.updated(), draft.id(), draft.version());
        events.publishEvent(new ContentAudit("import_content", admin, draft.id(), summary));
        return summary;
    }

    private Map<String, MediaAsset> validateCatalog(ContentImportValidator.Pack pack, Map<String, UUID> levels) {
        var issues = new ArrayList<ContentImportValidator.Issue>();
        var types = repository.exerciseSchemas();
        Map<String, JsonSchema> parsedSchemas = new HashMap<>();
        var declared = new LinkedHashMap<String, MediaAsset>();
        var references = new ArrayList<MediaReference>();
        var lexicon = pack.lexicon();
        for (var unit : pack.units().values()) {
            if (!levels.containsKey(value(unit.data(), "level"))) {
                issue(issues, unit, "", "Cấp độ chưa được cấu hình");
            }
        }
        for (var sense : lexicon.data().path("senses")) {
            if (!levels.containsKey(value(sense, "level"))) {
                issue(issues, lexicon, value(sense, "id"), "Cấp độ chưa được cấu hình");
            }
        }
        collectMedia(lexicon, "", lexicon.data(), declared, references, issues);
        for (var lesson : pack.lessons().values()) {
            for (var exercise : lesson.data().path("exercises")) {
                String id = value(exercise, "id");
                String type = value(exercise, "type");
                if (!types.containsKey(type)) {
                    issue(issues, lesson, id, "Loại bài tập chưa có trong danh mục");
                } else {
                    var schema = parsedSchemas.computeIfAbsent(type, code -> validator.catalogSchema(types.get(code)));
                    schema.validate(exercise).stream().limit(10).forEach(error ->
                            issue(issues, lesson, id, error.getMessage()));
                }
                collectMedia(lesson, id, exercise, declared, references, issues);
            }
        }
        var knownKinds = new HashMap<String, String>();
        for (var ref : references) {
            var existing = knownKinds.computeIfAbsent(ref.key(), key -> repository.mediaKind(key).orElse(""));
            if (!existing.isEmpty() && !existing.equals(ref.kind())) {
                issue(issues, ref.document(), ref.exercise(), "Media key đã dùng cho loại khác: " + ref.key());
            } else if (existing.isEmpty() && !declared.containsKey(ref.key())) {
                issue(issues, ref.document(), ref.exercise(), "Thiếu media key: " + ref.key());
            }
        }
        failIfInvalid(issues);
        return declared;
    }

    private static void collectMedia(ContentImportValidator.Document document, String exercise, JsonNode node,
                                     Map<String, MediaAsset> declared, List<MediaReference> references,
                                     List<ContentImportValidator.Issue> issues) {
        ContentImportValidator.walkMedia(node, (key, kind, credit) -> {
            references.add(new MediaReference(document, exercise, key, kind));
            if (credit.isObject()) {
                var asset = new MediaAsset(kind, credit);
                var previous = declared.putIfAbsent(key, asset);
                if (previous != null && !previous.equals(asset)) {
                    issue(issues, document, exercise, "Credit không thống nhất cho media key: " + key);
                }
            }
        });
    }

    @Transactional(readOnly = true)
    public List<ContentRepository.Release> releases() {
        return repository.releases();
    }

    @Transactional
    public ContentRepository.Release publish(UUID id, UUID admin) {
        var release = lockedRelease(id);
        if (!"draft".equals(release.status()) || release.lessonCount() == 0) {
            throw new ApiException(ErrorCode.CONFLICT, "Cần bản nháp có bài học để phát hành");
        }
        if (repository.publishLessons(id) != release.lessonCount()) {
            throw new ApiException(ErrorCode.CONFLICT, "Phiên bản bài học trong bản nháp đã thay đổi");
        }
        repository.publish(id, admin, OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC));
        events.publishEvent(new ContentAudit("publish_release", admin, id, null));
        return requireRelease(id);
    }

    @Transactional
    public ContentRepository.Release rollback(UUID id, UUID admin) {
        var release = lockedRelease(id);
        if (!"published".equals(release.status()) || !repository.isLatestPublished(release)) {
            throw new ApiException(ErrorCode.CONFLICT, "Chỉ có thể thu hồi bản đang phát hành mới nhất");
        }
        repository.rollback(release);
        events.publishEvent(new ContentAudit("rollback_release", admin, id, null));
        return requireRelease(id);
    }

    private ContentRepository.Release lockedRelease(UUID id) {
        repository.lockCourse(requireRelease(id).courseId());
        return requireRelease(id);
    }

    private ContentRepository.Release requireRelease(UUID id) {
        return repository.release(id).orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
    }

    record ImportSummary(int newLessons, int updatedLessons, int newSenses, int updatedSenses,
                         int newSymbols, int updatedSymbols, UUID draftId, int draftVersion) {}
    record MediaAsset(String kind, JsonNode credit) {}
    record MediaReference(ContentImportValidator.Document document, String exercise, String key, String kind) {}
    record ContentAudit(String action, UUID admin, UUID release, ImportSummary summary) {}

    private static final class Counts {
        private final Map<ContentRepository.Change, Integer> values = new EnumMap<>(ContentRepository.Change.class);

        void add(ContentRepository.Change change) {
            values.merge(change, 1, Integer::sum);
        }

        int created() {
            return values.getOrDefault(ContentRepository.Change.NEW, 0);
        }

        int updated() {
            return values.getOrDefault(ContentRepository.Change.UPDATED, 0);
        }
    }
}

@org.springframework.stereotype.Component
class ContentAuditLog {

    private static final Logger LOG = LoggerFactory.getLogger(ContentAuditLog.class);

    @TransactionalEventListener
    public void record(ContentService.ContentAudit audit) {
        LOG.atInfo().addKeyValue("action", audit.action()).addKeyValue("admin_id", audit.admin())
                .addKeyValue("release_id", audit.release())
                .log("action={} admin_id={} release_id={} summary={}",
                        audit.action(), audit.admin(), audit.release(), audit.summary());
    }
}
