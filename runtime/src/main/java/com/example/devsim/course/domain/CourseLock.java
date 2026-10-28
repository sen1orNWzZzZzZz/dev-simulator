package com.example.devsim.course.domain;

import com.example.devsim.task.application.TaskPackageManifestBuilder.Entry;

import java.util.List;

public record CourseLock(String specVersion, String compilerVersion, String validationLevel,
                         String courseId, String version, String sourceDigest, String contentDigest,
                         List<Entry> files, List<CourseImageResolver.ImageLock> images,
                         List<LessonLock> lessons) {
    public static final String SPEC = "devsim.course.lock/v1";
    public static final String COMPILER = "1";
    public static final String STATIC_ONLY = "STATIC_ONLY";

    public record LessonLock(String id, String version, String taskDir, String packageDigest,
                             List<String> dependsOn) {
    }
}
