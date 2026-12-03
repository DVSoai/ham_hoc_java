package vn.hamhoc.content;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ContentImportTest {

    private final ContentImportValidator validator = new ContentImportValidator();
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void schemaAndCrossChecksRejectInvalidInputBeforeDatabaseAccess() throws Exception {
        var repository = mock(ContentRepository.class);
        var events = mock(ApplicationEventPublisher.class);
        var service = new ContentService(repository, validator, events, Clock.systemUTC());
        var files = sampleUnit();
        var lesson = (ObjectNode) json.readTree(files.get(2).bytes());
        lesson.put("estimated_minutes", 100);
        files.set(2, new ContentImportValidator.Upload(files.get(2).name(), json.writeValueAsBytes(lesson)));
        assertThatThrownBy(() -> service.importContent(files, UUID.randomUUID()))
                .isInstanceOfSatisfying(ContentImportValidator.InvalidContent.class, error ->
                        assertThat(error.issues).anyMatch(issue -> issue.message().contains("20")));
        lesson.put("estimated_minutes", 7);
        ((ObjectNode) lesson.path("exercises").get(2)).put("answer", "missing");
        files.set(2, new ContentImportValidator.Upload(files.get(2).name(), json.writeValueAsBytes(lesson)));
        assertThatThrownBy(() -> service.importContent(files, UUID.randomUUID()))
                .isInstanceOfSatisfying(ContentImportValidator.InvalidContent.class, error ->
                        assertThat(error.issues).anyMatch(issue -> issue.exercise().equals("e03")
                                && issue.message().contains("không nằm trong options")));
        verifyNoInteractions(repository, events);
    }

    @Test
    void mediaKindComesFromTheStructuredReferenceField() throws Exception {
        var found = new ArrayList<String>();
        ContentImportValidator.walkMedia(json.readTree("""
                {"audio":{"key":"a.mp3"},"image_key":{"key":"a.webp"},"stroke_asset":{"key":"a.svg"}}
                """), (key, kind, credit) -> found.add(key + ":" + kind));
        assertThat(found).containsExactly("a.mp3:audio", "a.webp:image", "a.svg:stroke");
    }

    @Test
    void writesAndStagesOnlyChangedLessonsByStableCode() throws Exception {
        var repository = mock(ContentRepository.class);
        var events = mock(ApplicationEventPublisher.class);
        var service = new ContentService(repository, validator, events, Clock.systemUTC());
        UUID course = UUID.randomUUID();
        UUID admin = UUID.randomUUID();
        UUID unit = UUID.randomUUID();
        UUID changed = UUID.randomUUID();
        UUID unchanged = UUID.randomUUID();
        var draft = new ContentRepository.Draft(UUID.randomUUID(), 4);
        when(repository.lockCourse("vi-ko")).thenReturn(Optional.of(course));
        when(repository.levels(course)).thenReturn(Map.of("l0", UUID.randomUUID(), "l1", UUID.randomUUID()));
        var exerciseSchemas = new java.util.HashMap<String, String>();
        var pack = validator.validate(sampleUnit());
        pack.lessons().values().forEach(doc -> doc.data().path("exercises")
                .forEach(ex -> exerciseSchemas.put(ex.path("type").asText(), "{}")));
        when(repository.exerciseSchemas()).thenReturn(exerciseSchemas);
        when(repository.saveSense(eq(course), any(), any()))
                .thenReturn(new ContentRepository.Saved(UUID.randomUUID(), ContentRepository.Change.UNCHANGED));
        when(repository.saveSymbol(eq(course), any()))
                .thenReturn(new ContentRepository.Saved(UUID.randomUUID(), ContentRepository.Change.UNCHANGED));
        when(repository.saveUnit(any(), any())).thenReturn(unit);
        when(repository.draft(course, admin)).thenReturn(draft);
        var saved = new ContentRepository.SavedLesson(changed, 2, ContentRepository.Change.UPDATED);
        when(repository.saveLesson(eq(unit), any(JsonNode.class))).thenAnswer(call ->
                ((JsonNode) call.getArgument(1)).path("id").asText().equals("vi-ko.l0.u1.l01")
                        ? saved : new ContentRepository.SavedLesson(unchanged, 1, ContentRepository.Change.UNCHANGED));

        var summary = service.importContent(sampleUnit(), admin);

        assertThat(summary.updatedLessons()).isEqualTo(1);
        assertThat(summary.draftVersion()).isEqualTo(4);
        verify(repository).includeLesson(draft.id(), saved);
        verify(repository).appendLessonVersion(eq(saved), any(), any(), any(), eq(admin));
        verify(repository, never()).appendLessonVersion(
                eq(new ContentRepository.SavedLesson(unchanged, 1, ContentRepository.Change.UNCHANGED)),
                any(), any(), any(), eq(admin));
        verify(events).publishEvent(any(ContentService.ContentAudit.class));
    }

    @Test
    void repositoryDoesNotRewriteAnUnchangedLessonOrIncrementItsVersion() throws Exception {
        var jdbc = mock(JdbcTemplate.class);
        var repository = new ContentRepository(jdbc);
        var doc = json.readTree("{\"id\":\"vi-ko.l0.u1.l01\"}");
        UUID lesson = UUID.randomUUID();
        when(jdbc.query(anyString(), org.mockito.ArgumentMatchers
                .<org.springframework.jdbc.core.RowMapper<ContentRepository.ExistingLesson>>any(),
                eq(doc.toString()), eq("vi-ko.l0.u1.l01")))
                .thenReturn(List.of(new ContentRepository.ExistingLesson(lesson, 7, true)));

        assertThat(repository.saveLesson(UUID.randomUUID(), doc))
                .isEqualTo(new ContentRepository.SavedLesson(lesson, 7, ContentRepository.Change.UNCHANGED));
        verify(jdbc, never()).queryForObject(anyString(), org.mockito.ArgumentMatchers
                .<org.springframework.jdbc.core.RowMapper<ContentRepository.SavedLesson>>any(),
                any(), any(), any(), any(), any(), any());
    }

    private List<ContentImportValidator.Upload> sampleUnit() throws Exception {
        var files = new ArrayList<ContentImportValidator.Upload>();
        for (String name : List.of("lexicon.json", "l0_u1/unit.json", "l0_u1/lesson_01.json",
                "l0_u1/lesson_02.json", "l0_u1/lesson_07.json")) {
            try (var input = getClass().getResourceAsStream("/content/vi-ko/" + name)) {
                files.add(new ContentImportValidator.Upload(name, Objects.requireNonNull(input).readAllBytes()));
            }
        }
        return files;
    }
}
