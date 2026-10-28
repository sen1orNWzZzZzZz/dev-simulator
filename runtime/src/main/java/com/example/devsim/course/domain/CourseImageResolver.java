package com.example.devsim.course.domain;

public interface CourseImageResolver {
    /** Local image ID is a Docker content/config digest, not an OCI registry manifest digest. */
    ImageLock resolve(String reference);

    record ImageLock(String reference, String imageId, String platform) {
    }
}
