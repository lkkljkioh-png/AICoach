import java.lang.management.*;
import java.nio.file.*;
import java.util.regex.*;
import javax.management.*;

// Loaded only into the two local QA JVMs. No network listener.
public final class LoadMetrics {
    public static void premain(String file) {
        Thread.ofPlatform().daemon().name("qa-local-sampler").start(() -> {
            try {
                Path csv=Path.of(file);
                if (!Files.exists(csv)) Files.writeString(csv,
                    "epochMs,pid,heap,nonHeap,postGC,collections,gcMs,threads,nmtCommittedKiB,otherCommittedKiB,active,idle,pending\n");
                var mem=ManagementFactory.getMemoryMXBean();
                var server=ManagementFactory.getPlatformMBeanServer();
                long nativeKB=-1,otherKB=-1;
                for (int i=0; ; i++) {
                    if (i%15==0) {
                        String nmt=(String) server.invoke(new ObjectName("com.sun.management:type=DiagnosticCommand"),
                            "vmNativeMemory",new Object[]{new String[]{"summary","scale=KB"}},new String[]{"[Ljava.lang.String;"});
                        var m=Pattern.compile("Total:.*committed=(\\d+)KB").matcher(nmt);
                        if (m.find()) nativeKB=Long.parseLong(m.group(1));
                        var heap=Pattern.compile("Java Heap .*committed=(\\d+)KB").matcher(nmt);
                        if (heap.find()) otherKB=nativeKB-Long.parseLong(heap.group(1));
                    }
                    long count=0,ms=0,after=0;
                    for (var gc:ManagementFactory.getGarbageCollectorMXBeans()) {
                        count+=Math.max(0,gc.getCollectionCount());
                        ms+=Math.max(0,gc.getCollectionTime());
                    }
                    for (var pool:ManagementFactory.getMemoryPoolMXBeans()) {
                        var usage=pool.getCollectionUsage();
                        if(pool.getType()==MemoryType.HEAP && usage!=null) after+=usage.getUsed();
                    }
                    String hikari="-1,-1,-1";
                    for(var name:server.queryNames(new ObjectName("com.zaxxer.hikari:type=Pool (*)"),null)) {
                        hikari=server.getAttribute(name,"ActiveConnections")+","+server.getAttribute(name,"IdleConnections")
                            +","+server.getAttribute(name,"ThreadsAwaitingConnection");
                    }
                    Files.writeString(csv,System.currentTimeMillis()+","+ProcessHandle.current().pid()+","
                        +mem.getHeapMemoryUsage().getUsed()+","+mem.getNonHeapMemoryUsage().getUsed()+","
                        +after+","+count+","+ms+","+ManagementFactory.getThreadMXBean().getThreadCount()
                        +","+nativeKB+","+otherKB+","+hikari+"\n", StandardOpenOption.APPEND);
                    Thread.sleep(2000);
                }
            } catch(Exception e) {
                System.err.println("QA sampler stopped: "+e.getClass().getSimpleName());
            }
        });
    }
}
