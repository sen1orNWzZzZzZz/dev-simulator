package com.example.devsim.verification.application;

import com.example.devsim.checker.domain.CheckerRegistry;
import com.example.devsim.checker.infrastructure.FileContentChecker;
import com.example.devsim.checker.infrastructure.RedisCommandChecker;
import com.example.devsim.checker.infrastructure.RedisConfigChecker;
import com.example.devsim.course.application.CoursePackageValidator;
import com.example.devsim.task.application.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class VerificationProtocolTest {
    @TempDir Path directory;
    Path task;
    final ObjectMapper json=new ObjectMapper();
    final TaskYamlLoader loader=new TaskYamlLoader();
    TaskPackageValidator validator;

    @BeforeEach void setup() throws Exception {
        Path source=Path.of("../course-packages/redis-verified-basics");
        try(var paths=Files.walk(source)) {
            for(Path path:paths.toList()) {
                Path target=directory.resolve(source.relativize(path));
                if(Files.isDirectory(path)) Files.createDirectories(target); else Files.copy(path,target);
            }
        }
        task=directory.resolve("tasks/redis-runtime-verification");
        validator=new TaskPackageValidator(loader,new TaskSchemaValidator(),new TaskSemanticValidator(new CheckerRegistry(List.of(new FileContentChecker(),new RedisConfigChecker(),new RedisCommandChecker()))));
    }
    private ObjectNode read(String file) throws Exception { return (ObjectNode)json.readTree(Files.readString(task.resolve(file))); }
    private void write(String file,ObjectNode value) throws Exception { Files.writeString(task.resolve(file),json.writeValueAsString(value)); }

    @Test void sampleHasCompleteGoalsAndCounterexamples() { assertThat(validator.validatePackage(task).issues()).isEmpty();assertThat(new CoursePackageValidator(validator,loader).validatePackage(directory).issues()).isEmpty(); }
    @Test void unknownVersionAndUnrecognizedFieldsFailClosed() throws Exception {
        var plan=read("verification.json");plan.put("specVersion","future/v2");write("verification.json",plan);
        assertThat(validator.validatePackage(task).isValid()).isFalse();
    }
    @Test void requiredGoalsCannotPointToChecksOutsideCompletion() throws Exception {
        var plan=read("verification.json");((ObjectNode)plan.path("goals").get(0)).putArray("checks").add("missing");write("verification.json",plan);
        assertThat(validator.validatePackage(task).issues()).anyMatch(issue -> issue.message().contains("unknown check"));
    }
    @Test void negativeCasesMustCoverEveryRequiredGoal() throws Exception {
        var suite=read("tests/author-suite.json");((ObjectNode)suite.path("cases").get(2).path("expect")).putArray("failedChecks").add("runtime-aof");write("tests/author-suite.json",suite);
        assertThat(validator.validatePackage(task).issues()).anyMatch(issue -> issue.message().contains("challenge each required goal"));
    }
    @Test void missingFixtureAndPrivateMaterialInStarterAreRejected() throws Exception {
        Files.delete(task.resolve("tests/fixtures/reference.sh"));assertThat(validator.validatePackage(task).isValid()).isFalse();
        Files.writeString(task.resolve("tests/fixtures/reference.sh"),"true");
        var definition=read("task.yaml");((ObjectNode)definition.path("environment").path("workspace")).put("template",".");write("task.yaml",definition);
        assertThat(validator.validatePackage(task).issues()).anyMatch(issue -> issue.message().contains("exclude verification"));
    }
    @Test void complexGoalLevelsAreNotSilentlyExecutedByNativeChecks() throws Exception {
        var plan=read("verification.json");((ObjectNode)plan.path("goals").get(0)).put("level","PERFORMANCE");write("verification.json",plan);
        assertThat(validator.validatePackage(task).issues()).anyMatch(issue -> issue.message().contains("Runner"));
    }
    @Test void windowsLineEndingsAreDiagnosedBeforeContainerExecution() throws Exception {
        Files.writeString(task.resolve("tests/fixtures/reference.sh"),"#!/bin/bash\r\nexit 0\r\n");
        assertThat(validator.validatePackage(task).issues()).anyMatch(issue -> issue.message().contains("LF line endings"));
    }
    @Test void privateFixtureSubdirectoryCannotBeUsedAsLearnerStarter() throws Exception {
        Files.createDirectories(task.resolve("tests/fixtures/hidden"));
        var definition=read("task.yaml");
        ((ObjectNode)definition.path("environment").path("workspace")).put("template","tests/fixtures/hidden");
        write("task.yaml",definition);
        assertThat(validator.validatePackage(task).issues()).anyMatch(issue -> issue.message().contains("exclude verification"));
    }
    @Test void unrecognizedProtocolFieldsFailClosed() throws Exception {
        var plan=read("verification.json");plan.put("trustMe",true);write("verification.json",plan);
        assertThat(validator.validatePackage(task).isValid()).isFalse();
    }
    @Test void fixtureCannotTraverseIntoTheLearnerWorkspace() throws Exception {
        Files.writeString(task.resolve("workspace/starter/answer.sh"),"exit 0\n");
        var suite=read("tests/author-suite.json");
        ((ObjectNode)suite.path("cases").get(1)).put("setup","tests/fixtures/../../workspace/starter/answer.sh");
        write("tests/author-suite.json",suite);
        assertThat(validator.validatePackage(task).isValid()).isFalse();
    }
    @Test void initialCaseCannotModifyTheStarterToManufactureAFailure() throws Exception {
        var suite=read("tests/author-suite.json");
        ((ObjectNode)suite.path("cases").get(0)).put("setup","tests/fixtures/wrong-file.sh");
        write("tests/author-suite.json",suite);
        assertThat(validator.validatePackage(task).issues()).anyMatch(issue -> issue.message().contains("unmodified learner starter"));
    }
    @Test void courseOutcomesMustReferenceExistingRequiredGoals() throws Exception {
        var course=(ObjectNode)json.readTree(Files.readString(directory.resolve("course.json")));
        ((ObjectNode)course.path("goalMappings").get(0)).put("goalId","unknown");Files.writeString(directory.resolve("course.json"),json.writeValueAsString(course));
        assertThat(new CoursePackageValidator(validator,loader).validatePackage(directory).issues()).anyMatch(issue -> issue.code().equals("COURSE_OUTCOME_UNCOVERED"));
    }
    @Test void anyConditionCannotMakeARequiredGoalOptional() throws Exception {
        var definition=read("task.yaml");
        var completion=(ObjectNode)definition.path("steps").get(1).path("completion");
        var alternatives=completion.get("all").deepCopy();completion.removeAll();completion.set("any",alternatives);write("task.yaml",definition);
        assertThat(validator.validatePackage(task).issues()).anyMatch(issue -> issue.message().contains("necessary positive conditions"));
    }
}
