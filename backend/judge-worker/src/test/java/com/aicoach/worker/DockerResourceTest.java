package com.aicoach.worker;

import com.aicoach.judge.LocalProtocol;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="AICOACH_DOCKER_TESTS", matches="1")
class DockerResourceTest {
    private final String env = "qa-" + UUID.randomUUID();

    private ContainerReaper worker(String environment, LocalProtocol key) {
        return new ContainerReaper(new ContainerReaper.Settings(environment,1,1,3),key,
                job -> LocalProtocol.State.UNKNOWN,args -> DockerCli.run(args,3),System::nanoTime);
    }

    private String inventory() {
        return DockerCli.run(List.of("docker","ps","-aq","--no-trunc","--filter","label=aicoach_env="+env),3);
    }

    @Test void realWaitTimeoutTmpfsIsolationAndSimultaneousReapers() throws Exception {
        byte[] key = new byte[32];
        new SecureRandom().nextBytes(key);
        var seal = new LocalProtocol(Base64.getEncoder().encodeToString(key));
        try (var owner = worker(env,seal); var first = worker(env,seal);
             var second = worker(env,seal); var foreign = worker(env+"-other",seal)) {
            assertEquals("",inventory());
            var run = owner.begin(LocalProtocol.Job.direct(),5);
            var command = DockerRunner.buildDockerCommand("Python",
                    "import time;open('/tmp/qa-marker','w').close();time.sleep(60)",run.name());
            command.add(2,"-d");
            command.addAll(command.indexOf("-i")+1,owner.labels(run));
            String id = DockerCli.run(command,5);
            try {
                assertNotNull(id);
                assertTrue(id.matches("[0-9a-f]{64}"));
                assertEquals(id,inventory());
                first.scan();
                second.scan();
                foreign.scan();
                long start = System.nanoTime();
                assertNull(DockerCli.run(List.of("docker","wait",id),1));
                long ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start);
                assertTrue(ms>=900 && ms<5000,"wait timeout ms="+ms);
                System.out.println("docker wait timeout ms="+ms);
                assertEquals("",DockerCli.run(List.of("docker","exec",id,"test","-f","/tmp/qa-marker"),3));
                assertEquals("true|none|1",DockerCli.run(List.of("docker","container","inspect","--format",
                        "{{.HostConfig.ReadonlyRootfs}}|{{.HostConfig.NetworkMode}}|{{len .HostConfig.Tmpfs}}",id),3));
                assertNull(DockerCli.run(List.of("docker","container","inspect","missing-"+env),3));
                owner.end(run);
                Thread.sleep(5500);
                foreign.scan();
                assertEquals(id,inventory());
                try (var pool = Executors.newFixedThreadPool(2)) {
                    var gate = new CyclicBarrier(2);
                    var a = pool.submit(() -> { gate.await(3,TimeUnit.SECONDS); first.scan(); return true; });
                    var b = pool.submit(() -> { gate.await(3,TimeUnit.SECONDS); second.scan(); return true; });
                    assertTrue(a.get(15,TimeUnit.SECONDS));
                    assertTrue(b.get(15,TimeUnit.SECONDS));
                }
                assertEquals("",inventory());
                first.scan();
                assertEquals("",inventory());
            } finally {
                String remaining = inventory();
                if (remaining != null && remaining.matches("[0-9a-f]{64}") &&
                        ("/"+run.name()).equals(DockerCli.run(List.of("docker","container","inspect",
                                "--format","{{.Name}}",remaining),3))) {
                    DockerCli.run(List.of("docker","rm","-f",remaining),3);
                }
            }
        }
    }
}
