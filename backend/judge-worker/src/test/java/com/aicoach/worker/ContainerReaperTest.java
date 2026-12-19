package com.aicoach.worker;

import com.aicoach.judge.LocalProtocol;
import com.aicoach.judge.LocalProtocol.Job;
import com.aicoach.judge.LocalProtocol.State;
import org.junit.jupiter.api.Test;

import java.net.ServerSocket;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

import static org.junit.jupiter.api.Assertions.*;

class ContainerReaperTest {
    private static final String ID = "a".repeat(64);
    private final LocalProtocol protocol = randomProtocol();
    private final Job job = new Job("VALIDATE",UUID.randomUUID().toString(),"b".repeat(64));
    private final AtomicLong seconds = new AtomicLong();
    private final AtomicReference<State> state = new AtomicReference<>(State.STALE);
    private final List<List<String>> deletes = new ArrayList<>();
    private String metadata;
    private boolean fail;
    private boolean peerRemoving;
    private int inspections;
    private String replace;
    private final ContainerReaper.Settings settings = new ContainerReaper.Settings("qa",1,2,2);

    private static LocalProtocol randomProtocol() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return new LocalProtocol(Base64.getEncoder().encodeToString(bytes));
    }

    private ContainerReaper instance() {
        return new ContainerReaper(settings,protocol,j -> state.get(),args -> {
            if (args.contains("ps")) return peerRemoving && args.contains("id="+ID) ? "removing" : ID;
            if (args.contains("inspect")) {
                if (++inspections > 1 && replace != null) return replace;
                return metadata;
            }
            deletes.add(args);
            if (fail) return null;
            metadata = null;
            return ID;
        }, () -> TimeUnit.SECONDS.toNanos(seconds.get()));
    }

    private ContainerReaper.Execution register(ContainerReaper owner, Job job) {
        var e = owner.begin(job,5);
        metadata = ID+"|/"+e.name()+"|"+owner.signed(e);
        return e;
    }

    @Test void protectLocalAndOtherWorkerThenRemoveOnlyStaleFullId() {
        try (var owner=instance(); var peer=instance()) {
            var e = register(owner,job);
            assertEquals(18,owner.labels(e).size());
            state.set(State.ACTIVE);
            owner.scan();
            peer.scan();
            seconds.set(100);
            peer.scan();
            state.set(State.STALE);
            owner.scan();
            assertTrue(deletes.isEmpty());
            owner.end(e);
            peer.scan();
            peer.scan();
            assertEquals(List.of(List.of("docker","rm","-f",ID)),deletes);
        }
    }

    @Test void outageAndDirectJobsGetEntireExecutionBudgetPlusGrace() {
        for (var kind : List.of(job,Job.direct())) {
            try (var owner=instance(); var peer=instance()) {
                deletes.clear();
                register(owner,kind);
                state.set(State.UNKNOWN);
                seconds.set(1);
                peer.scan();
                seconds.set(7);
                peer.scan();
                assertTrue(deletes.isEmpty());
                seconds.set(8);
                peer.scan();
                assertEquals(1,deletes.size());
            }
        }
    }

    @Test void invalidIdentityAndReplacementBeforeRemovalFailClosed() {
        try (var owner=instance(); var peer=instance()) {
            var e = register(owner,job);
            String valid = metadata;
            peer.scan();
            seconds.set(3);
            for (String invalid : List.of(valid.replace("|qa|","|other|"),valid.replace(e.name(),"other"),
                    valid.replace(job.id(),UUID.randomUUID().toString()),valid+"bad",valid.replace(ID,"c".repeat(64)))) {
                metadata = invalid;
                peer.scan();
            }
            inspections = 0;
            metadata = valid;
            replace = valid.replace(ID,"d".repeat(64));
            peer.scan();
            assertEquals(2,inspections);
            assertTrue(deletes.isEmpty());
        }
    }

    @Test void overlappingPeerRemovalDoesNotRetry() {
        try (var owner=instance(); var peer=instance()) {
            register(owner,job);
            fail = true;
            peerRemoving = true;
            peer.scan();
            seconds.set(2);
            peer.scan();
            assertEquals(1,deletes.size());
        }
    }

    @Test void retriesLimitedAndSubsequentSweepCanRecover() {
        try (var owner=instance(); var peer=instance()) {
            register(owner,job);
            fail = true;
            peer.scan();
            seconds.set(1);
            peer.scan();
            assertTrue(deletes.isEmpty());
            seconds.set(2);
            peer.scan();
            assertEquals(2,deletes.size());
            fail = false;
            peer.scan();
            assertEquals(3,deletes.size());
        }
    }

    @Test void concurrentSweepSkipsInFlightScan() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var count = new AtomicInteger();
        try (var reaper = new ContainerReaper(settings,protocol,j -> State.UNKNOWN,args -> {
            count.incrementAndGet();
            entered.countDown();
            try { release.await(3,TimeUnit.SECONDS); }
            catch (InterruptedException e) { throw new AssertionError(e); }
            return "";
        },System::nanoTime)) {
            var thread = Thread.startVirtualThread(reaper::scan);
            assertTrue(entered.await(2,TimeUnit.SECONDS));
            reaper.scan();
            release.countDown();
            thread.join(3000);
            assertEquals(1,count.get());
        }
    }

    @Test void probeRequiresAuthenticatedResponseAndFreshChallenge() throws Exception {
        for (boolean valid : List.of(true,false)) {
            try (var server=new ServerSocket(); var pool=Executors.newVirtualThreadPerTaskExecutor()) {
                server.bind(LocalProtocol.address(0));
                server.setSoTimeout(3000);
                var response = pool.submit(() -> {
                    try (var socket = server.accept()) {
                        return protocol.authenticatePull(socket,j -> {
                            assertEquals(job,j);
                            return State.STALE;
                        });
                    } catch (java.io.IOException badKey) {
                        assertFalse(valid);
                        return false;
                    }
                });
                var client = valid ? protocol : randomProtocol();
                assertEquals(valid ? State.STALE : State.UNKNOWN,client.probe(server.getLocalPort(),job));
                assertFalse(response.get(4,TimeUnit.SECONDS));
            }
        }
    }

    public static class SlowProcess {
        public static void main(String[] args) throws Exception { Thread.sleep(30000); }
    }

    @Test void processTimeoutAndMissingBinaryAreBounded() throws Exception {
        long start = System.nanoTime();
        var java = ProcessHandle.current().info().command().orElseThrow();
        var root = Path.of(SlowProcess.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        assertNull(DockerCli.run(List.of(java,"-cp",root.toString(),SlowProcess.class.getName()),1));
        long millis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start);
        assertTrue(millis>=900 && millis<5000,"timeout ms="+millis);
        assertNull(DockerCli.run(List.of("missing-cli-"+UUID.randomUUID()),1));
    }

    @Test void rejectInvalidConfiguration() {
        assertThrows(IllegalArgumentException.class,() -> ContainerReaper.Settings.from(Map.of("AICOACH_ENV","*")));
        assertThrows(IllegalArgumentException.class,() -> ContainerReaper.Settings.from(Map.of("AICOACH_REAP_SECONDS","0")));
    }
}
