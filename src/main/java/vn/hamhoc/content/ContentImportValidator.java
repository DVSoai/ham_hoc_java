package vn.hamhoc.content;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SpecVersion;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

@Component
class ContentImportValidator {

    private static final String SCHEMA = "https://hamhoc.app/schema/v1/";
    private final ObjectMapper json = new ObjectMapper()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private final JsonSchemaFactory factory;
    private final Map<String, JsonSchema> schemas;

    ContentImportValidator() {
        factory = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012,
                builder -> builder.schemaMappers(map -> map.mapPrefix(SCHEMA, "classpath:content/schema/")));
        schemas = Map.of("lexicon", factory.getSchema(SchemaLocation.of(SCHEMA + "lexicon.schema.json")),
                "unit", factory.getSchema(SchemaLocation.of(SCHEMA + "unit.schema.json")),
                "lesson", factory.getSchema(SchemaLocation.of(SCHEMA + "lesson.schema.json")));
    }

    JsonSchema catalogSchema(String schema) {
        return factory.getSchema(schema);
    }

    Pack validate(List<Upload> uploads) {
        var issues = new ArrayList<Issue>();
        var units = new LinkedHashMap<String, Document>();
        var lessons = new LinkedHashMap<String, Document>();
        Document lexicon = null;
        if (uploads.isEmpty()) {
            issues.add(new Issue("import", "", "Cần tải lên các tệp nội dung JSON"));
        }
        for (Upload upload : uploads) {
            String name = basename(upload.name());
            String kind = switch (name) {
                case "lexicon.json" -> "lexicon";
                case "unit.json" -> "unit";
                default -> name.matches("lesson_[0-9]{2}\\.json") ? "lesson" : "";
            };
            if (kind.isEmpty()) {
                issues.add(new Issue(upload.name(), "", "Tên tệp nội dung không hợp lệ"));
                continue;
            }
            JsonNode tree;
            try {
                tree = json.readTree(upload.bytes());
            } catch (IOException e) {
                issues.add(new Issue(upload.name(), "", "JSON không hợp lệ"));
                continue;
            }
            if (tree == null || !tree.isObject()) {
                issues.add(new Issue(upload.name(), "", "Tệp phải chứa một đối tượng JSON"));
                continue;
            }
            Document document = new Document(upload.name(), tree);
            if (invalidPostgresText(tree)) {
                issue(issues, document, "", "JSON chứa ký tự Unicode không hợp lệ");
                continue;
            }
            var errors = schemas.get(kind).validate(tree);
            if (!errors.isEmpty()) {
                errors.stream().limit(30).forEach(error ->
                        issue(issues, document, error.getInstanceLocation().toString(), error.getMessage()));
                walkMedia(tree, (key, mediaKind, credit) -> {
                    if (credit.isMissingNode()) {
                        issue(issues, document, "", "Thiếu credit cho media key " + key);
                    }
                });
                continue;
            }
            checkPath(document, name, kind, issues);
            if ("lexicon".equals(kind)) {
                if (lexicon != null) {
                    issue(issues, document, "", "Chỉ nhận một lexicon mỗi lần nhập");
                }
                lexicon = document;
            } else {
                var index = "unit".equals(kind) ? units : lessons;
                if (index.putIfAbsent(value(tree, "id"), document) != null) {
                    issue(issues, document, "", "Trùng mã nội dung");
                }
            }
        }
        if (lexicon == null) {
            issues.add(new Issue("lexicon.json", "", "Thiếu lexicon hợp lệ"));
        }
        if (units.isEmpty()) {
            issues.add(new Issue("unit.json", "", "Thiếu mục lục unit hợp lệ"));
        }
        failIfInvalid(issues);
        String course = value(lexicon.data(), "course");
        Map<String, String> refs = validateLexicon(lexicon, course, issues);
        Set<String> listed = new HashSet<>();
        for (var unit : units.values()) {
            var tree = unit.data();
            String unitId = unitCode(tree);
            if (!unitId.equals(value(tree, "id")) || !course.equals(value(tree, "course"))) {
                issue(issues, unit, "", "Mã unit không khớp khóa, cấp hoặc thứ tự");
            }
            Set<String> entries = new HashSet<>();
            for (var entry : tree.path("lessons")) {
                String code = value(entry, "id");
                String expectedFile = lessonFile(entry);
                if (!entries.add(code) || !code.equals(lessonCode(unitId, entry))) {
                    issue(issues, unit, code, "Mã bài sai hoặc trùng trong mục lục");
                }
                if (entry.has("file")) {
                    listed.add(code);
                    Document lesson = lessons.get(code);
                    if (lesson == null || !expectedFile.equals(value(entry, "file"))
                            || !value(lesson.data(), "kind").equals(value(entry, "kind"))) {
                        issue(issues, unit, code, "Tệp bài học thiếu hoặc không khớp mục lục: " + expectedFile);
                    }
                }
            }
        }
        for (var lesson : lessons.values()) {
            String id = value(lesson.data(), "id");
            if (!listed.contains(id) || !id.equals(lessonCode(unitCode(lesson.data()), lesson.data()))) {
                issue(issues, lesson, "", "Mã bài không khớp mục lục, khóa, cấp hoặc thứ tự");
            }
            validateLesson(lesson, refs, course, issues);
        }
        failIfInvalid(issues);
        return new Pack(course, lexicon, units, lessons, refs);
    }

    private static boolean invalidPostgresText(JsonNode node) {
        if (node.isTextual()) {
            return invalidPostgresText(node.asText());
        }
        var fields = node.fieldNames();
        while (fields.hasNext()) {
            if (invalidPostgresText(fields.next())) {
                return true;
            }
        }
        for (var child : node) {
            if (invalidPostgresText(child)) {
                return true;
            }
        }
        return false;
    }

    private static boolean invalidPostgresText(String text) {
        return text.codePoints().anyMatch(code -> code == 0 || (code >= 0xd800 && code <= 0xdfff));
    }

    private static void checkPath(Document doc, String name, String kind, List<Issue> issues) {
        var tree = doc.data();
        String folder = value(tree, "level") + "_u" + tree.path("unit").asInt();
        String path = doc.file().replace('\\', '/');
        String suffix = "lexicon".equals(kind) ? value(tree, "course") + "/" + name
                : folder + "/" + name;
        if (path.contains("/") && !path.equals(suffix) && !path.endsWith("/" + suffix)) {
            issue(issues, doc, "", "Đường dẫn không khớp nội dung");
        }
        if ("lesson".equals(kind) && !name.equals(lessonFile(tree))) {
            issue(issues, doc, "", "Tên tệp không khớp thứ tự bài");
        }
    }

    private static Map<String, String> validateLexicon(Document doc, String course, List<Issue> issues) {
        Map<String, String> refs = new HashMap<>();
        String prefix = course.substring(3) + "-";
        for (var sense : doc.data().path("senses")) {
            String id = value(sense, "id");
            if (refs.putIfAbsent(id, "sense") != null || !id.startsWith(prefix + value(sense, "term") + "-")) {
                issue(issues, doc, id, "Mã nghĩa sai hoặc trùng");
            }
            if ("vi-ko".equals(course)) {
                sense.path("examples").forEach(example -> checkCopula(value(example, "text"), doc, id, issues));
            }
            checkLanguages(sense.path("meaning"), doc, id, issues);
            checkLanguages(sense.path("note"), doc, id, issues);
            sense.path("examples").forEach(example -> checkLanguages(example.path("translation"), doc, id, issues));
        }
        for (var symbol : doc.data().path("symbols")) {
            String id = value(symbol, "id");
            if (refs.putIfAbsent(id, "symbol") != null || !id.equals(prefix + "sym-" + value(symbol, "symbol"))
                    || value(symbol, "symbol").codePointCount(0, value(symbol, "symbol").length()) > 10) {
                issue(issues, doc, id, "Mã ký hiệu sai, quá dài hoặc trùng");
            }
        }
        return refs;
    }

    private static void checkLanguages(JsonNode translations, Document doc, String id, List<Issue> issues) {
        translations.fieldNames().forEachRemaining(lang -> {
            if (!lang.matches("[a-z]{2,3}(-[A-Za-z]{2})?") || lang.length() > 5) {
                issue(issues, doc, id, "Mã ngôn ngữ bản dịch không hợp lệ: " + lang);
            }
        });
    }

    private static void validateLesson(Document doc, Map<String, String> refs, String course, List<Issue> issues) {
        Set<String> keys = new HashSet<>();
        Set<String> intros = new HashSet<>();
        for (var exercise : doc.data().path("exercises")) {
            String key = value(exercise, "id");
            String type = value(exercise, "type");
            if (!keys.add(key)) {
                issue(issues, doc, key, "Trùng id bài tập");
            }
            for (String field : List.of("sense", "symbol")) {
                if (exercise.has(field)) {
                    String ref = value(exercise, field);
                    if (!field.equals(refs.get(ref))) {
                        issue(issues, doc, key, "Tham chiếu " + ref + " không có trong lexicon đúng loại");
                    }
                    if (type.equals("word_intro") || type.equals("symbol_intro")) {
                        intros.add(ref);
                    }
                }
            }
            for (String ref : strings(exercise.path("practices"))) {
                if (!refs.containsKey(ref)) {
                    issue(issues, doc, key, "Tham chiếu " + ref + " không có trong lexicon");
                }
            }
            validateExercise(doc, exercise, key, type, course, issues);
        }
        for (String ref : strings(doc.data().path("introduces"))) {
            if (!refs.containsKey(ref) || !intros.contains(ref)) {
                issue(issues, doc, "", "introduces thiếu mục hoặc thẻ giới thiệu: " + ref);
            }
        }
    }

    private static final Set<String> BLANK_TYPES = Set.of("fill_blank", "particle_choice", "measure_word", "conjugate");
    private static final Pattern COPULA = Pattern.compile("([가-힣]+?)(이에요|예요)");
    private static final String INITIALS = "ㄱㄲㄴㄷㄸㄹㅁㅂㅃㅅㅆㅇㅈㅉㅊㅋㅌㅍㅎ";
    private static final String MEDIALS = "ㅏㅐㅑㅒㅓㅔㅕㅖㅗㅘㅙㅚㅛㅜㅝㅞㅟㅠㅡㅢㅣ";
    private static final String FINALS = " ㄱㄲㄳㄴㄵㄶㄷㄹㄺㄻㄼㄽㄾㄿㅀㅁㅂㅄㅅㅆㅇㅈㅊㅋㅌㅍㅎ";

    private static void validateExercise(Document doc, JsonNode ex, String key, String type, String course,
                                         List<Issue> issues) {
        String answer = value(ex, "answer");
        String correct = "";
        Set<String> optionIds = new HashSet<>();
        Set<String> texts = new HashSet<>();
        for (var option : ex.path("options")) {
            String id = value(option, "id");
            String label = value(option, "text");
            if (!optionIds.add(id) || (!label.isEmpty() && !texts.add(label))) {
                issue(issues, doc, key, "Trùng mã hoặc chữ lựa chọn");
            }
            if (answer.equals(id)) {
                correct = label;
            }
        }
        if (ex.has("options") && !optionIds.contains(answer)) {
            issue(issues, doc, key, "answer " + answer + " không nằm trong options");
        }
        if ("dialogue_step".equals(type)) {
            Set<String> speakers = new HashSet<>();
            ex.path("speakers").forEach(s -> speakers.add(value(s, "id")));
            if (!speakers.contains(value(ex, "learner"))) {
                issue(issues, doc, key, "learner không phải speaker");
            }
            ex.path("lines").forEach(line -> {
                if (!speakers.contains(value(line, "speaker"))) {
                    issue(issues, doc, key, "speaker chưa khai báo");
                }
            });
        }
        String said = audioText(ex.path("answer_audio"));
        String sentence = value(ex, "sentence");
        String full = BLANK_TYPES.contains(type) && !correct.isEmpty() ? sentence.replace("___", correct) : "";
        if (!full.isEmpty() && !said.isEmpty() && !said.contains(full)) {
            issue(issues, doc, key, "Câu điền khác answer_audio");
        }
        List<String> tokens = strings(ex.path("tokens"));
        if (Set.of("arrange_sentence", "translate_choose").contains(type)) {
            if (!said.isEmpty() && !String.join(" ", tokens).equals(said)) {
                issue(issues, doc, key, "Các token ghép khác answer_audio");
            }
            if (strings(ex.path("distractors")).stream().anyMatch(tokens::contains)) {
                issue(issues, doc, key, "Distractor trùng token đúng");
            }
        }
        if ("syllable_build".equals(type)
                && (!compose(strings(ex.path("parts"))).equals(answer) || (!said.isEmpty() && !said.equals(answer)))) {
            issue(issues, doc, key, "Jamo ghép được hoặc answer_audio khác answer");
        }
        if (!"vi-ko".equals(course)) {
            return;
        }
        List<String> checked = new ArrayList<>(List.of(audioText(ex.path("audio")), said, String.join(" ", tokens),
                full.isEmpty() ? correct : full));
        for (String field : List.of("stem", "target")) {
            var block = ex.path(field);
            if (!"true_false".equals(type) || ex.path("answer").asBoolean()) {
                checked.add(value(block, "text"));
            }
            checked.add(audioText(block.path("audio")));
        }
        for (String field : List.of("examples", "lines")) {
            ex.path(field).forEach(item -> checked.add(value(item, "text")));
        }
        checked.forEach(text -> checkCopula(text, doc, key, issues));
        if ("particle_choice".equals(type)) {
            String before = sentence.split("___", -1)[0].stripTrailing();
            if (!before.isEmpty() && !correct.isEmpty()) {
                char last = before.charAt(before.length() - 1);
                for (String pair : List.of("은는", "이가", "을를", "과와")) {
                    if (hangul(last) && pair.contains(correct)
                            && !correct.equals(String.valueOf(pair.charAt(batchim(last) ? 0 : 1)))) {
                        issue(issues, doc, key, "Tiểu từ không khớp patchim");
                    }
                }
            }
        }
    }

    private static String compose(List<String> parts) {
        if (parts.size() < 2 || parts.size() > 3 || parts.stream().anyMatch(part -> part.length() != 1)) {
            return "";
        }
        int i = INITIALS.indexOf(parts.get(0));
        int m = MEDIALS.indexOf(parts.get(1));
        int f = parts.size() == 3 ? FINALS.indexOf(parts.get(2)) : 0;
        return i < 0 || m < 0 || f < 0 ? "" : String.valueOf((char) (0xac00 + (i * 21 + m) * 28 + f));
    }

    private static boolean hangul(char letter) {
        return letter >= 0xac00 && letter <= 0xd7a3;
    }

    private static boolean batchim(char letter) {
        return (letter - 0xac00) % 28 != 0;
    }

    private static void checkCopula(String text, Document doc, String key, List<Issue> issues) {
        var matches = COPULA.matcher(text);
        while (matches.find()) {
            String noun = matches.group(1);
            String expected = batchim(noun.charAt(noun.length() - 1)) ? "이에요" : "예요";
            if (!expected.equals(matches.group(2))) {
                issue(issues, doc, key, matches.group() + " phải dùng " + expected);
            }
        }
    }

    static void walkMedia(JsonNode node, MediaVisitor visit) {
        walkMedia(node, "", visit);
    }

    private static void walkMedia(JsonNode node, String field, MediaVisitor visit) {
        if (node.isObject()) {
            if (node.path("key").isTextual()) {
                visit.accept(value(node, "key"), mediaKind(field), node.path("credit"));
            }
            node.fields().forEachRemaining(entry -> walkMedia(entry.getValue(), entry.getKey(), visit));
        } else if (node.isArray()) {
            node.forEach(child -> walkMedia(child, field, visit));
        }
    }

    static String mediaKind(String field) {
        return switch (field) {
            case "image", "image_key" -> "image";
            case "stroke_asset" -> "stroke";
            // The v4 schema only allows the key/credit object for audio references.
            default -> "audio";
        };
    }

    @FunctionalInterface
    interface MediaVisitor {
        void accept(String key, String kind, JsonNode credit);
    }

    private static String audioText(JsonNode audio) {
        return value(audio.path("tts"), "text");
    }

    static String unitCode(JsonNode tree) {
        return value(tree, "course") + "." + value(tree, "level") + ".u" + tree.path("unit").asInt();
    }

    private static String lessonCode(String unit, JsonNode tree) {
        return unit + String.format(Locale.ROOT, ".l%02d", tree.path("order").asInt());
    }

    private static String lessonFile(JsonNode tree) {
        return String.format(Locale.ROOT, "lesson_%02d.json", tree.path("order").asInt());
    }

    static String value(JsonNode node, String field) {
        return node.path(field).asText("");
    }

    static String optional(JsonNode node, String field) {
        return node.path(field).asText(null);
    }

    static List<String> strings(JsonNode array) {
        var strings = new ArrayList<String>();
        array.forEach(item -> strings.add(item.asText()));
        return strings;
    }

    static String basename(String path) {
        return path.substring(Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\')) + 1);
    }

    static void issue(List<Issue> issues, Document doc, String exercise, String message) {
        issues.add(new Issue(doc.file(), exercise, message));
    }

    static void failIfInvalid(List<Issue> issues) {
        if (!issues.isEmpty()) {
            throw new InvalidContent(issues);
        }
    }

    record Upload(String name, byte[] bytes) {}
    record Document(String file, JsonNode data) {}
    record Issue(String file, String exercise, String message) {}
    record Pack(String course, Document lexicon, Map<String, Document> units, Map<String, Document> lessons,
                Map<String, String> refs) {}

    static final class InvalidContent extends RuntimeException {
        final List<Issue> issues;

        InvalidContent(List<Issue> issues) {
            this.issues = List.copyOf(issues);
        }
    }
}
