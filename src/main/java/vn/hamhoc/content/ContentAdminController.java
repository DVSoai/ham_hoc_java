package vn.hamhoc.content;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartHttpServletRequest;
import vn.hamhoc.common.error.ErrorResponse;
import vn.hamhoc.common.error.ErrorCode;
import vn.hamhoc.common.security.AuthUser;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/v1/admin/content")
class ContentAdminController {

    private final ContentService service;

    ContentAdminController(ContentService service) {
        this.service = service;
    }

    @PostMapping(value = "/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    ContentService.ImportSummary importContent(@AuthenticationPrincipal AuthUser admin,
                                               MultipartHttpServletRequest request) {
        var uploads = new ArrayList<ContentImportValidator.Upload>();
        request.getMultiFileMap().forEach((name, parts) -> parts.forEach(part -> {
            try {
                uploads.add(new ContentImportValidator.Upload(name, part.getBytes()));
            } catch (IOException e) {
                throw new ContentImportValidator.InvalidContent(List.of(
                        new ContentImportValidator.Issue(name, "", "Không đọc được tệp")));
            }
        }));
        return service.importContent(uploads, admin.userId());
    }

    @GetMapping("/releases")
    List<ContentRepository.Release> releases() {
        return service.releases();
    }

    @PostMapping("/releases/{id}/publish")
    ContentRepository.Release publish(@PathVariable UUID id, @AuthenticationPrincipal AuthUser admin) {
        return service.publish(id, admin.userId());
    }

    @PostMapping("/releases/{id}/rollback")
    ContentRepository.Release rollback(@PathVariable UUID id, @AuthenticationPrincipal AuthUser admin) {
        return service.rollback(id, admin.userId());
    }

    @ExceptionHandler(org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    ErrorResponse invalidReleaseId() {
        var code = ErrorCode.BAD_REQUEST;
        return ErrorResponse.of(code.code(), code.defaultMessage());
    }

    @ExceptionHandler(ContentImportValidator.InvalidContent.class)
    @ResponseStatus(HttpStatus.UNPROCESSABLE_CONTENT)
    ErrorBody invalidContent(ContentImportValidator.InvalidContent exception) {
        var code = ErrorCode.VALIDATION_FAILED;
        return new ErrorBody(new ErrorDetail(code.code(), code.defaultMessage(), exception.issues));
    }

    record ErrorBody(ErrorDetail error) {}
    record ErrorDetail(String code, String message, List<ContentImportValidator.Issue> details) {}
}
