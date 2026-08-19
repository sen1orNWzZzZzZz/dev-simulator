package com.example.devsim;

import com.example.devsim.task.application.TaskPackageValidator;
import com.example.devsim.task.application.ValidationReport;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.ExitCodeGenerator;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.SpringBootApplication;

import java.nio.file.Path;
import java.util.Arrays;

/**
 * Dev Simulator Runtime 入口。
 *
 * <ul>
 *   <li>默认：启动 HTTP/WebSocket API（M1 实验工作台后端）。</li>
 *   <li>{@code devsim task validate <dir>}：CLI 校验模式（profile=cli，不连数据库、不起 Web）。</li>
 * </ul>
 */
@SpringBootApplication
public class DevsimRuntimeApplication {

    public static void main(String[] args) {
        SpringApplication app = new SpringApplication(DevsimRuntimeApplication.class);
        if (isCliCommand(args)) {
            app.setWebApplicationType(WebApplicationType.NONE);
            app.setAdditionalProfiles("cli");
            System.exit(SpringApplication.exit(app.run(args)));
            return;
        }
        app.run(args);
    }

    private static boolean isCliCommand(String[] args) {
        return args.length > 0 && ("task".equals(args[0]) || "help".equals(args[0]) || "--help".equals(args[0]));
    }

    @org.springframework.context.annotation.Bean
    CommandLineRunner devsimCli(TaskPackageValidator validator) {
        return new CliRunner(validator);
    }

    static final class CliRunner implements CommandLineRunner, ExitCodeGenerator {

        private final TaskPackageValidator validator;
        private int exitCode = 0;

        CliRunner(TaskPackageValidator validator) {
            this.validator = validator;
        }

        @Override
        public void run(String... args) {
            if (!isCliCommand(args)) {
                return; // Web 服务模式：CLI 不执行
            }
            if (args.length == 3 && "task".equals(args[0]) && "validate".equals(args[1])) {
                ValidationReport report = validator.validatePackage(Path.of(args[2]));
                System.out.println(args[2] + ": " + report.render());
                this.exitCode = report.isValid() ? 0 : 1;
                return;
            }
            usage();
            this.exitCode = "help".equals(args[0]) || "--help".equals(args[0]) ? 0 : 2;
        }

        private static void usage() {
            System.out.println("devsim — Dev Simulator management CLI (M1)\n"
                    + "  task validate <package-dir>   Validate a task package (syntax/schema/semantics)");
        }

        @Override
        public int getExitCode() {
            return exitCode;
        }
    }
}
