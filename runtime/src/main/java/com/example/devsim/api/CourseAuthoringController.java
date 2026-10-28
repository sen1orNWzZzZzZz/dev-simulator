package com.example.devsim.api;

import com.example.devsim.course.application.CourseImportService;
import com.example.devsim.shared.error.ApiException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Profile;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/authoring/courses")
@Profile("!cli")
public class CourseAuthoringController {
    private final CourseImportService courses;
    private final com.example.devsim.course.application.CoursePublicationService publication;

    public CourseAuthoringController(CourseImportService courses,com.example.devsim.course.application.CoursePublicationService publication) {
        this.courses = courses;
        this.publication = publication;
    }

    @PostMapping("/{releaseId}:publish")
    @PreAuthorize("hasAnyRole('TASK_REVIEWER','PLATFORM_ADMIN')")
    public ApiResponse<CourseImportService.CourseView> publish(@PathVariable UUID releaseId,HttpServletRequest request) throws IOException {
        return ApiResponse.of(publication.publish(releaseId),request);
    }

    @GetMapping("/{releaseId}/verification-proof")
    @PreAuthorize("hasAnyRole('TASK_AUTHOR','TASK_REVIEWER','PLATFORM_ADMIN')")
    public ApiResponse<List<java.util.Map<String,Object>>> proof(@PathVariable UUID releaseId,HttpServletRequest request) { return ApiResponse.of(publication.proof(releaseId),request); }

    @PostMapping("/import")
    @PreAuthorize("hasAnyRole('TASK_AUTHOR', 'PLATFORM_ADMIN')")
    public ApiResponse<CourseImportService.CourseView> importDirectory(@RequestBody ImportRequest body,
                                                                      HttpServletRequest request) throws IOException {
        if (body.dir() == null || body.dir().isBlank()) throw ApiException.badRequest("COURSE_DIR_REQUIRED", "dir is required");
        return ApiResponse.of(courses.importDirectory(Path.of(body.dir()), request), request);
    }

    @PostMapping("/import-zip")
    @PreAuthorize("hasAnyRole('TASK_AUTHOR', 'PLATFORM_ADMIN')")
    public ApiResponse<CourseImportService.CourseView> importZip(@RequestParam("file") MultipartFile file,
                                                                HttpServletRequest request) throws IOException {
        if (file.isEmpty()) throw ApiException.badRequest("COURSE_ZIP_REQUIRED", "file is required");
        Path zip = Files.createTempFile("devsim-course-upload-", ".zip");
        try (var input = file.getInputStream()) {
            Files.copy(input, zip, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            return ApiResponse.of(courses.importZip(zip, request), request);
        } finally {
            Files.deleteIfExists(zip);
        }
    }

    @GetMapping
    @PreAuthorize("hasAnyRole('TASK_AUTHOR', 'TASK_REVIEWER', 'PLATFORM_ADMIN')")
    public ApiResponse<List<CourseImportService.CourseView>> list(HttpServletRequest request) {
        return ApiResponse.of(courses.list(), request);
    }

    @GetMapping("/{releaseId}")
    @PreAuthorize("hasAnyRole('TASK_AUTHOR', 'TASK_REVIEWER', 'PLATFORM_ADMIN')")
    public ApiResponse<CourseImportService.CourseView> get(@PathVariable UUID releaseId, HttpServletRequest request) {
        return ApiResponse.of(courses.get(releaseId), request);
    }

    public record ImportRequest(String dir) {
    }
}
