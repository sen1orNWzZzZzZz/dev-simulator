package com.example.devsim;

import com.example.devsim.task.application.TaskPackageValidator;
import com.example.devsim.task.application.ValidationReport;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.ExitCodeGenerator;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

import java.nio.file.Path;
import java.util.Arrays;

/**
 * M0 entry point — the {@code devsim} management CLI:
 *
 * <pre>
 *   devsim task validate &lt;package-dir&gt;
 * </pre>
 *
 * The HTTP/WebSocket API arrives with M1; the application context is shared so the
 * CLI exercises exactly the components the API will expose.
 */
@SpringBootApplication
public class DevsimRuntimeApplication {

    public static void main(String[] args) {
        System.exit(SpringApplication.exit(SpringApplication.run(DevsimRuntimeApplication.class, args)));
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
            if (args.length == 0 || "help".equals(args[0]) || "--help".equals(args[0])) {
                usage();
                return;
            }
            if (args.length == 3 && "task".equals(args[0]) && "validate".equals(args[1])) {
                ValidationReport report = validator.validatePackage(Path.of(args[2]));
                System.out.println(args[2] + ": " + report.render());
                this.exitCode = report.isValid() ? 0 : 1;
                return;
            }
            System.err.println("Unknown command: " + String.join(" ", Arrays.asList(args)));
            usage();
            this.exitCode = 2;
        }

        private static void usage() {
            System.out.println("devsim — Dev Simulator management CLI (M0)\n"
                    + "  task validate <package-dir>   Validate a task package (syntax/schema/semantics)");
        }

        @Override
        public int getExitCode() {
            return exitCode;
        }
    }
}
