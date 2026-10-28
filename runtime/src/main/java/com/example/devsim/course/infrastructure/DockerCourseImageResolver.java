package com.example.devsim.course.infrastructure;

import com.example.devsim.course.domain.CourseImageResolver;
import com.example.devsim.sandbox.infrastructure.DockerClientFactory;
import com.example.devsim.shared.error.ApiException;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

@Component
@Profile("!cli")
public class DockerCourseImageResolver implements CourseImageResolver {
    private final DockerClientFactory docker;

    public DockerCourseImageResolver(DockerClientFactory docker) {
        this.docker = docker;
    }

    @Override
    public ImageLock resolve(String reference) {
        try {
            var image = docker.client().inspectImageCmd(reference).exec();
            return new ImageLock(reference, image.getId(), image.getOs() + "/" + image.getArch());
        } catch (Exception e) {
            throw ApiException.badRequest("COURSE_IMAGE_UNAVAILABLE",
                    "Image must already be available on the build host: " + reference);
        }
    }
}
