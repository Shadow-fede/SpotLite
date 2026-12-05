package com.spotlite.monitor;

import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Monitor delle risorse di SpotLite (CPU e RAM).
 *
 * La CPU viene calcolata come fa il Task Manager: tempo CPU consumato nell'intervallo dall'intero
 * albero di processi di SpotLite (questa JVM + motore librespot + browser del Web Player in
 * background) diviso per (tempo reale trascorso × numero di core logici).
 *
 * Versione precedente: cercava via reflection {@code getProcessCpuLoad} sulla classe interna del
 * JDK e chiamava {@code setAccessible(true)}, che con i moduli Java 17+ lancia
 * InaccessibleObjectException (ignorata) → il contatore restava a 0.0%. Inoltre misurava solo la
 * JVM dell'interfaccia e non i processi figli che eseguono effettivamente la riproduzione.
 */
public class SystemMonitor {
    private static final long INTERVAL_MS = 1000;

    private final int cores = Math.max(1, Runtime.getRuntime().availableProcessors());
    private final MemoryMXBean memoryBean = ManagementFactory.getMemoryMXBean();
    private final com.sun.management.OperatingSystemMXBean sunOsBean;

    private final Map<Long, Long> lastCpuNanosByPid = new HashMap<>();
    private long lastSampleNanos = 0;
    private long lastUpdate = 0;
    private boolean processTreeSupported = true;

    private double cachedRamMb = 0.0;
    private float cachedCpuPct = 0.0f;
    private float cachedJvmCpuPct = 0.0f;
    private int cachedProcessCount = 1;

    public SystemMonitor() {
        com.sun.management.OperatingSystemMXBean bean = null;
        try {
            if (ManagementFactory.getOperatingSystemMXBean() instanceof com.sun.management.OperatingSystemMXBean b) {
                bean = b;
            }
        } catch (Throwable ignored) {}
        this.sunOsBean = bean;
        update();
    }

    public synchronized void update() {
        long now = System.currentTimeMillis();
        if (lastUpdate != 0 && now - lastUpdate < INTERVAL_MS) return;
        lastUpdate = now;

        cachedRamMb = (memoryBean.getHeapMemoryUsage().getUsed() + memoryBean.getNonHeapMemoryUsage().getUsed())
                / (1024.0 * 1024.0);

        if (sunOsBean != null) {
            double load = sunOsBean.getProcessCpuLoad();
            if (load >= 0) cachedJvmCpuPct = (float) (load * 100.0);
        }

        if (processTreeSupported) {
            try {
                sampleProcessTree();
                return;
            } catch (Throwable t) {
                processTreeSupported = false;
            }
        }
        cachedCpuPct = cachedJvmCpuPct;
        cachedProcessCount = 1;
    }

    private void sampleProcessTree() {
        long wallNanos = System.nanoTime();
        Map<Long, Long> current = new HashMap<>();
        ProcessHandle self = ProcessHandle.current();
        addCpu(self, current);
        self.descendants().forEach(p -> addCpu(p, current));

        if (lastSampleNanos != 0) {
            long elapsed = wallNanos - lastSampleNanos;
            long delta = 0;
            for (Map.Entry<Long, Long> e : current.entrySet()) {
                Long prev = lastCpuNanosByPid.get(e.getKey());
                // Un processo appena nato conta per intero solo se è comparso in questo intervallo
                long d = prev != null ? e.getValue() - prev : Math.min(e.getValue(), elapsed * cores);
                if (d > 0) delta += d;
            }
            if (elapsed > 0) {
                double pct = delta * 100.0 / ((double) elapsed * cores);
                cachedCpuPct = (float) Math.max(0.0, Math.min(100.0, pct));
            }
        }
        lastCpuNanosByPid.clear();
        lastCpuNanosByPid.putAll(current);
        lastSampleNanos = wallNanos;
        cachedProcessCount = current.size();

        if (current.isEmpty()) throw new IllegalStateException("totalCpuDuration non disponibile");
    }

    private static void addCpu(ProcessHandle p, Map<Long, Long> out) {
        try {
            Optional<Duration> d = p.info().totalCpuDuration();
            d.ifPresent(duration -> out.put(p.pid(), duration.toNanos()));
        } catch (Throwable ignored) {}
    }

    /** RAM in uso dalla JVM di SpotLite (heap + non-heap). */
    public synchronized double getRamMb() {
        return cachedRamMb;
    }

    /** CPU dell'intero albero di processi di SpotLite, in % della capacità totale della macchina. */
    public synchronized float getCpuPct() {
        return cachedCpuPct;
    }

    /** CPU della sola JVM dell'interfaccia. */
    public synchronized float getJvmCpuPct() {
        return cachedJvmCpuPct;
    }

    /** Numero di processi monitorati (JVM + figli). */
    public synchronized int getProcessCount() {
        return cachedProcessCount;
    }
}
