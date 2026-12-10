package io.kestra.plugin.ansible.runner;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import org.junit.jupiter.api.Test;

import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.property.Property;
import io.kestra.core.runners.DefaultRunContext;
import io.kestra.core.runners.RunContext;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.plugin.ansible.runner.AnsibleRunnerComprehensiveTest.ComprehensiveMockRunner;
import io.kestra.plugin.ansible.runner.models.Inventory;
import io.kestra.plugin.ansible.runner.models.Project;
import io.kestra.plugin.ansible.runner.models.RunnerEnv;

import jakarta.inject.Inject;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.assertThrows;

@KestraTest
class AnsibleRunnerVaultPasswordFileTest {
    private static final String VAULT_FILE_PASSWORD = "file-vault-pass-123";
    private static final String VAULT_FILE_NAME = "vault-pass.txt";

    @Inject
    private RunContextFactory runContextFactory;

    private RunContext newRunContext() {
        var dummyTask = AnsibleRunner.builder().id("vault-password-file-" + System.nanoTime()).type(AnsibleRunner.class.getName()).build();
        var runContext = (DefaultRunContext) runContextFactory.of(dummyTask, Map.of());
        return runContextFactory.initializer().forExecutor(runContext);
    }

    private AnsibleRunner task(ComprehensiveMockRunner runner, RunnerEnv runnerEnv) {
        return AnsibleRunner.builder()
            .taskRunner(runner)
            .outputLogFile(Property.ofValue(true))
            .failOnErrors(Property.ofValue(false))
            .runnerEnv(runnerEnv)
            .project(Project.builder().source(Property.ofValue("- hosts: localhost\n  tasks:\n    - ping:\n")).build())
            .inventory(Inventory.builder().inline(Property.ofValue("localhost ansible_connection=local\n")).build())
            .build();
    }

    private Path writePasswordFile(RunContext runContext, String name, String content) throws Exception {
        var path = runContext.workingDir().path().resolve(name);
        Files.writeString(path, content, StandardCharsets.UTF_8);
        return path;
    }

    @Test
    void vaultPasswordFileIsCopiedIntoRunnerEnvAndUsedOnTheCommandLine() throws Exception {
        var runContext = newRunContext();
        writePasswordFile(runContext, VAULT_FILE_NAME, VAULT_FILE_PASSWORD + "\n");

        var output = task(
            ComprehensiveMockRunner.builder().build(),
            RunnerEnv.builder().vaultPasswordFile(Property.ofValue(VAULT_FILE_NAME)).build()
        ).run(runContext);

        var envBackup = runContext.workingDir().path().resolve("runner/env_backup");
        var cmdline = Files.readString(envBackup.resolve("cmdline"));
        assertThat(cmdline, containsString("--vault-password-file /runner/env/vault-password"));
        assertThat(cmdline, not(containsString("--ask-vault-pass")));
        assertThat(cmdline, not(containsString(VAULT_FILE_PASSWORD)));

        assertThat(Files.readString(envBackup.resolve("vault-password")), is(VAULT_FILE_PASSWORD + "\n"));

        try (var is = runContext.storage().getFile(output.getOutputLogFile())) {
            assertThat(new String(is.readAllBytes(), StandardCharsets.UTF_8), not(containsString(VAULT_FILE_PASSWORD)));
        }
    }

    @Test
    void vaultPasswordFileWithVaultPasswordFailsWithAClearMessage() throws Exception {
        var runContext = newRunContext();
        writePasswordFile(runContext, VAULT_FILE_NAME, VAULT_FILE_PASSWORD);

        var runnerEnv = RunnerEnv.builder()
            .vaultPassword(Property.ofValue("inline-pass"))
            .vaultPasswordFile(Property.ofValue(VAULT_FILE_NAME))
            .build();

        var e = assertThrows(IllegalArgumentException.class, () -> task(ComprehensiveMockRunner.builder().build(), runnerEnv).run(runContext));
        assertThat(e.getMessage(), containsString("runnerEnv.vaultPassword and runnerEnv.vaultPasswordFile cannot be used together"));
    }

    @Test
    void blankVaultPasswordFileFailsAndNamesTheFile() throws Exception {
        var runContext = newRunContext();
        writePasswordFile(runContext, VAULT_FILE_NAME, "  \n");

        var runnerEnv = RunnerEnv.builder().vaultPasswordFile(Property.ofValue(VAULT_FILE_NAME)).build();

        var e = assertThrows(IllegalArgumentException.class, () -> task(ComprehensiveMockRunner.builder().build(), runnerEnv).run(runContext));
        assertThat(e.getMessage(), containsString("resolved to an empty file: '" + VAULT_FILE_NAME + "'"));
    }

    @Test
    void missingVaultPasswordFileFailsAndNamesTheFile() {
        var runContext = newRunContext();
        var runnerEnv = RunnerEnv.builder().vaultPasswordFile(Property.ofValue("does-not-exist.txt")).build();

        var e = assertThrows(IllegalArgumentException.class, () -> task(ComprehensiveMockRunner.builder().build(), runnerEnv).run(runContext));
        assertThat(e.getMessage(), containsString("runnerEnv.vaultPasswordFile could not be read: 'does-not-exist.txt'"));
    }

    @Test
    void vaultPasswordScriptIsRejected() throws Exception {
        var runContext = newRunContext();
        writePasswordFile(runContext, VAULT_FILE_NAME, "#!/bin/sh\necho " + VAULT_FILE_PASSWORD + "\n");

        var runnerEnv = RunnerEnv.builder().vaultPasswordFile(Property.ofValue(VAULT_FILE_NAME)).build();

        var e = assertThrows(IllegalArgumentException.class, () -> task(ComprehensiveMockRunner.builder().build(), runnerEnv).run(runContext));
        assertThat(e.getMessage(), containsString("resolved to a script"));
        assertThat(e.getMessage(), containsString("scripts are not supported"));
    }

    @Test
    void noVaultPasswordFileLeavesCommandLineUnchanged() throws Exception {
        var runContext = newRunContext();

        task(ComprehensiveMockRunner.builder().build(), RunnerEnv.builder().build()).run(runContext);

        var cmdline = Files.readString(runContext.workingDir().path().resolve("runner/env_backup/cmdline"));
        assertThat(cmdline, not(containsString("--vault-password-file")));
        assertThat(Files.exists(runContext.workingDir().path().resolve("runner/env_backup/vault-password")), is(false));
    }
}
