package com.example.devsim;

import com.example.devsim.course.application.CoursePackageValidator;
import com.example.devsim.course.application.CourseCompiler;
import com.example.devsim.course.infrastructure.DockerCourseImageResolver;
import com.example.devsim.sandbox.infrastructure.DockerClientFactory;
import com.example.devsim.task.application.TaskPackageValidator;
import com.example.devsim.task.application.ValidationReport;
import com.example.devsim.task.application.TaskSchemaValidator;
import com.example.devsim.task.application.TaskSemanticValidator;
import com.example.devsim.task.application.TaskYamlLoader;
import com.example.devsim.checker.domain.CheckerRegistry;
import com.example.devsim.checker.infrastructure.CommandExistsChecker;
import com.example.devsim.checker.infrastructure.FileContentChecker;
import com.example.devsim.checker.infrastructure.FileExistsChecker;
import com.example.devsim.checker.infrastructure.HttpRequestChecker;
import com.example.devsim.checker.infrastructure.PortListeningChecker;
import com.example.devsim.checker.infrastructure.ProcessRunningChecker;
import com.example.devsim.checker.infrastructure.RedisCommandChecker;
import com.example.devsim.checker.infrastructure.RedisConfigChecker;
import com.example.devsim.checker.infrastructure.GitStateChecker;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

import java.nio.file.Path;
import java.util.List;

/**
 * Dev Simulator Runtime 入口。
 *
 * <ul>
 *   <li>默认：启动 HTTP/WebSocket API（M1 实验工作台后端）。</li>
 *   <li>{@code devsim task validate <dir>}：独立 CLI 校验（不启动 Spring、数据库或 Web）。</li>
 * </ul>
 */
@SpringBootApplication
public class DevsimRuntimeApplication {

    public static void main(String[] args) {
        if (isCliCommand(args)) {
            // CLI only needs the task validators. Starting the full Spring context also
            // creates runtime services whose repositories are disabled by the cli profile.
            System.exit(runCli(args));
            return;
        }
        SpringApplication.run(DevsimRuntimeApplication.class, args);
    }

    private static boolean isCliCommand(String[] args) {
        return args.length > 0 && ("task".equals(args[0]) || "course".equals(args[0])
                || "help".equals(args[0]) || "--help".equals(args[0]));
    }

    static int runCli(String... args) {
        if (args.length == 4 && "course".equals(args[0]) && "build".equals(args[1])) {
            String host = System.getenv("DOCKER_HOST");
            if (host == null || host.isBlank()) {
                host = System.getProperty("os.name").toLowerCase().contains("win")
                        ? "npipe:////./pipe/docker_engine" : "unix:///var/run/docker.sock";
            }
            DockerClientFactory docker = new DockerClientFactory(host);
            try {
                var loader = new TaskYamlLoader();
                var tasks = taskValidator(loader);
                var compiler = new CourseCompiler(new CoursePackageValidator(tasks, loader),
                        new com.example.devsim.task.application.TaskPackageManifestBuilder(), loader,
                        new DockerCourseImageResolver(docker));
                var result = compiler.build(Path.of(args[2]), Path.of(args[3]));
                System.out.println("Built " + result.lock().courseId() + "@" + result.lock().version()
                        + " packageDigest=" + result.manifest().packageDigest() + " validation=STATIC_ONLY");
                return 0;
            } catch (Exception e) {
                System.err.println("Course build failed: " + e.getMessage());
                return 1;
            } finally {
                docker.destroy();
            }
        }
        if (args.length == 3 && ("task".equals(args[0]) || "course".equals(args[0])) && "validate".equals(args[1])) {
            var loader = new TaskYamlLoader();
            var validator = taskValidator(loader);
            ValidationReport report = "course".equals(args[0])
                    ? new CoursePackageValidator(validator, loader).validatePackage(Path.of(args[2]))
                    : validator.validatePackage(Path.of(args[2]));
            System.out.println(args[2] + ": " + report.render());
            if ("course".equals(args[0])) {
                System.out.println("Static validation only; author test suites and runtime scenarios were not executed.");
            }
            return report.isValid() ? 0 : 1;
        }
        System.out.println("devsim — Dev Simulator management CLI\n"
                + "  task validate <package-dir>   Validate a task package (syntax/schema/semantics)\n"
                + "  course validate <course-dir>  Validate a course and all referenced tasks (static only)\n"
                + "  course build <source> <out>   Build a new locked course directory (local Docker images required)");
        return args.length > 0 && ("help".equals(args[0]) || "--help".equals(args[0])) ? 0 : 2;
    }

    private static TaskPackageValidator taskValidator(TaskYamlLoader loader) {
        var checkers = new CheckerRegistry(List.of(
                new CommandExistsChecker(), new FileExistsChecker(), new FileContentChecker(),
                new ProcessRunningChecker(), new PortListeningChecker(), new HttpRequestChecker(),
                new RedisCommandChecker(), new RedisConfigChecker(), new GitStateChecker(),
                new com.example.devsim.checker.infrastructure.PythonAcceptanceChecker()));
        return new TaskPackageValidator(loader, new TaskSchemaValidator(), new TaskSemanticValidator(checkers));
    }
}
