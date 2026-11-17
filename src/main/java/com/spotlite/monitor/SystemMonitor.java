package com.spotlite.monitor;

import java.lang.management.ManagementFactory;
import java.lang.management.OperatingSystemMXBean;
import java.lang.reflect.Method;

public class SystemMonitor {
    private double cachedRamMb = 0.0;
    private float cachedCpuPct = 0.0f;
    private long lastUpdate = 0;
    private Method getProcessCpuLoadMethod = null;
    private Object osBean = null;

    public SystemMonitor() {
        try {
            OperatingSystemMXBean bean = ManagementFactory.getOperatingSystemMXBean();
            this.osBean = bean;
            // OperatingSystemMXBean standard or com.sun.management.OperatingSystemMXBean
            for (Method m : bean.getClass().getMethods()) {
                if (m.getName().equals("getProcessCpuLoad") && m.getParameterCount() == 0) {
                    m.setAccessible(true);
                    this.getProcessCpuLoadMethod = m;
                    break;
                }
            }
        } catch (Exception ignored) {}
        update();
    }

    public synchronized void update() {
        long now = System.currentTimeMillis();
        if (now - lastUpdate >= 1000 || lastUpdate == 0) {
            Runtime rt = Runtime.getRuntime();
            long usedBytes = rt.totalMemory() - rt.freeMemory();
            this.cachedRamMb = usedBytes / (1024.0 * 1024.0);

            if (getProcessCpuLoadMethod != null && osBean != null) {
                try {
                    Object val = getProcessCpuLoadMethod.invoke(osBean);
                    if (val instanceof Number n) {
                        double load = n.doubleValue();
                        if (load >= 0.0) {
                            this.cachedCpuPct = (float) (load * 100.0);
                        }
                    }
                } catch (Exception ignored) {}
            }
            lastUpdate = now;
        }
    }

    public synchronized double getRamMb() {
        return cachedRamMb;
    }

    public synchronized float getCpuPct() {
        return cachedCpuPct;
    }
}
