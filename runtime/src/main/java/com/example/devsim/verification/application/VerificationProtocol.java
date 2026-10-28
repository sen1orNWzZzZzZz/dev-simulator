package com.example.devsim.verification.application;

import com.example.devsim.checker.domain.ConditionEvaluator;
import com.example.devsim.shared.error.ApiException;
import com.example.devsim.shared.error.ValidationIssue;
import com.example.devsim.task.domain.CheckDefinition;
import com.example.devsim.task.domain.ConditionNode;
import com.example.devsim.task.domain.TaskDefinition;
import com.example.devsim.verification.domain.AuthorSuite;
import com.example.devsim.verification.domain.VerificationSpec;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SpecVersion;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.*;

/** Pure, versioned authoring contracts shared by CLI, import and runtime gates. */
public final class VerificationProtocol {
    public static final String PLAN = "verification.json";
    public static final String SUITE = "tests/author-suite.json";
    public static final String ENGINE_VERSION = "native-suite/1";
    private static final ObjectMapper JSON = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);
    private static final JsonSchema GOALS = schema("verification-v1.json");
    private static final JsonSchema CASES = schema("author-suite-v1.json");
    private static final Set<String> NATIVE = Set.of("command.exists", "file.exists", "file.content", "process.running", "port.listening", "http.request", "redis.command", "redis.config", "git.state", "python.acceptance");

    private VerificationProtocol() {}

    public static List<ValidationIssue> validate(Path root, TaskDefinition task) {
        List<ValidationIssue> issues = new ArrayList<>();
        if (!Files.exists(root.resolve(PLAN)) && !Files.exists(root.resolve(SUITE))) return issues;
        try {
            VerificationSpec plan = readPlan(root);
            AuthorSuite suite = readSuite(root);
            Map<String, CheckDefinition> checks = new LinkedHashMap<>();
            for (var step : task.steps()) for (var check : ConditionEvaluator.collectChecks(step.completion())) add(checks, check);
            if (task.completion().finalChecks() != null) for (var check : task.completion().finalChecks()) add(checks, check);
            Set<String> necessary = new HashSet<>();
            for (var step : task.steps()) if (task.completion().requiredSteps().contains(step.id())) necessary.addAll(necessary(step.completion()));
            if (task.completion().finalChecks() != null) task.completion().finalChecks().forEach(check -> necessary.add(check.id()));
            Set<String> goalIds = new HashSet<>();
            for (var goal : plan.goals()) {
                if (!goalIds.add(goal.id())) throw invalid("Duplicate goal ID: " + goal.id());
                if (!Set.of("STATE", "BEHAVIOR").contains(goal.level())) throw invalid("SCENARIO/PERFORMANCE require the future isolated task.test Runner capability");
                if (!checks.keySet().containsAll(goal.checks())) throw invalid("Goal references an unknown check: " + goal.id());
                if (goal.required() && !necessary.containsAll(goal.checks())) throw invalid("Required goal checks must be necessary positive conditions of task completion: " + goal.id());
            }
            if (plan.goals().stream().noneMatch(VerificationSpec.Goal::required)) throw invalid("At least one required goal is required");
            if (checks.values().stream().anyMatch(check -> !NATIVE.contains(check.type()))) throw invalid("This author-suite version supports registered native checks only");
            if (checks.size() > 50) throw invalid("Author suite supports at most 50 checks per task");
            Set<String> caseIds = new HashSet<>();
            Set<String> negativeChecks = new HashSet<>();
            int initial = 0, reference = 0, negatives = 0;
            for (var sample : suite.cases()) {
                if (!caseIds.add(sample.id())) throw invalid("Duplicate case ID: " + sample.id());
                if ("INITIAL".equals(sample.kind()) && sample.setup() != null) throw invalid("INITIAL must evaluate the unmodified learner starter without setup");
                if (sample.setup() != null) {
                    Path setup = safeFile(root, sample.setup());
                    if (!setup.toRealPath().startsWith(root.toRealPath().resolve("tests/fixtures"))) throw invalid("Author setup scripts must remain inside tests/fixtures");
                    if (Files.readString(setup).contains("\r")) throw invalid("Author setup scripts require LF line endings: " + sample.setup());
                }
                if (!checks.keySet().containsAll(sample.expect().failedChecks())) throw invalid("Case references an unknown check: " + sample.id());
                if ("REFERENCE".equals(sample.kind())) {
                    reference++;
                    if (!"PASSED".equals(sample.expect().status()) || !sample.expect().failedChecks().isEmpty()) throw invalid("Reference cases must pass all requirements");
                } else {
                    if (!"FAILED".equals(sample.expect().status()) || sample.expect().failedChecks().isEmpty()) throw invalid("Initial/negative cases must identify failed checks");
                    if ("INITIAL".equals(sample.kind())) initial++;
                    else { negatives++; negativeChecks.addAll(sample.expect().failedChecks()); }
                }
            }
            if (initial != 1 || reference < 1 || negatives < 2) throw invalid("Require one INITIAL, at least one REFERENCE and two NEGATIVE cases");
            for (var goal : plan.goals()) if (goal.required() && Collections.disjoint(goal.checks(), negativeChecks)) throw invalid("A negative case must challenge each required goal: " + goal.id());
            if (task.environment().services() != null && !task.environment().services().isEmpty()) throw invalid("Author suites currently require one container");
            if (task.environment().network() == null || !"none".equals(task.environment().network().outbound())) throw invalid("Author suites require network.outbound=none and preinstalled dependencies");
            if (task.environment().workspace()!=null && task.environment().workspace().template()!=null) {
                Path starter=root.resolve(task.environment().workspace().template()).normalize().toRealPath();
                Path base=root.toRealPath();
                if (!starter.startsWith(base) || !Files.isDirectory(starter)
                        || base.resolve(PLAN).startsWith(starter) || base.resolve(SUITE).startsWith(starter)
                        || base.resolve("tests/fixtures").startsWith(starter)
                        || starter.startsWith(base.resolve("tests"))
                        || starter.startsWith(base.resolve("checks"))) throw invalid("Starter template must exclude verification and author fixtures");
            }
        } catch (Exception failure) {
            issues.add(new ValidationIssue("SEMANTIC", "VERIFICATION_PROTOCOL_INVALID", PLAN, failure.getMessage() == null ? "Invalid verification protocol" : failure.getMessage()));
        }
        return List.copyOf(issues);
    }

    public static VerificationSpec readPlan(Path root) throws IOException { return JSON.treeToValue(read(root, PLAN, GOALS), VerificationSpec.class); }
    public static AuthorSuite readSuite(Path root) throws IOException { return JSON.treeToValue(read(root, SUITE, CASES), AuthorSuite.class); }
    public static boolean exists(Path root) { return Files.exists(root.resolve(PLAN)) || Files.exists(root.resolve(SUITE)); }

    public static Path safeFile(Path root, String relative) throws IOException {
        Path base = root.toRealPath();
        Path path = base.resolve(relative).normalize();
        if (!path.startsWith(base) || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || !path.toRealPath().startsWith(base)) throw invalid("Unsafe or missing authoring file: " + relative);
        if (Files.size(path) > 256 * 1024) throw invalid("Authoring file exceeds 256 KiB: " + relative);
        return path;
    }

    private static JsonNode read(Path root, String relative, JsonSchema schema) throws IOException {
        Path file = safeFile(root, relative);
        byte[] bytes;
        try (var input = Files.newInputStream(file)) { bytes = input.readNBytes(256 * 1024 + 1); }
        if (bytes.length > 256 * 1024) throw invalid("Authoring file exceeds size limit");
        JsonNode tree = JSON.readTree(bytes);
        if (tree == null || !schema.validate(tree).isEmpty()) throw invalid("Schema validation failed: " + relative);
        return tree;
    }

    private static Set<String> necessary(ConditionNode node) {
        if (node instanceof ConditionNode.Run run) return Set.of(run.check().id());
        if (node instanceof ConditionNode.Not) return Set.of();
        List<ConditionNode> children = node instanceof ConditionNode.All all ? all.children() : ((ConditionNode.Any) node).children();
        Set<String> result = new HashSet<>();
        boolean first = true;
        for (var child : children) {
            var keys = necessary(child);
            if (node instanceof ConditionNode.All || first) result.addAll(keys); else result.retainAll(keys);
            first = false;
        }
        return result;
    }

    private static void add(Map<String, CheckDefinition> checks, CheckDefinition check) {
        if (checks.putIfAbsent(check.id(), check) != null) throw invalid("Verification check IDs must be globally unique: " + check.id());
    }
    private static ApiException invalid(String message) { return ApiException.badRequest("VERIFICATION_PROTOCOL_INVALID", message); }
    private static JsonSchema schema(String name) {
        try (var input = VerificationProtocol.class.getResourceAsStream("/schemas/" + name)) {
            if (input == null) throw new IllegalStateException("Missing schema " + name);
            return JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012).getSchema(input);
        } catch (IOException failure) { throw new IllegalStateException(failure); }
    }
}
