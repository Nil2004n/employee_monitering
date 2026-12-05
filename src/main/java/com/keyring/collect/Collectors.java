package com.keyring.collect;

import com.keyring.auth.AuthState;
import com.keyring.auth.SupabaseConfig;
import com.keyring.collect.probe.GpuProbe;
import com.keyring.collect.probe.LocationProbe;
import com.keyring.collect.probe.NetworkProbe;
import com.keyring.collect.probe.Platform;
import com.keyring.collect.probe.Probe;
import com.keyring.collect.probe.ProcessProbe;
import com.keyring.sync.AppContext;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Standard engine assembly shared by the UI and {@code keyring collect}:
 * JDK sensor, Robot screenshots, file evidence, live binding source.
 * Returns null options when unconfigured (local defaults apply).
 */
public final class Collectors {
    private Collectors() {}

    public static CollectorEngine engine(AppContext ctx, Integer displayOverride,
                                         Integer sampleOverride, Integer shotOverride)
            throws IOException {
        SupabaseConfig config = ctx.config();
        int sampleSec = sampleOverride != null ? sampleOverride
                : config == null ? 5 : config.sampleSec();
        int shotSec = shotOverride != null ? shotOverride
                : config == null ? 300 : config.shotSec();
        if (sampleSec < 1 || shotSec < 10) {
            throw new IOException("invalid intervals: sample >= 1s, shot >= 10s.");
        }
        float quality = config == null ? 0.7f : config.shotQuality();
        long maxBytes = config == null ? 256L * 1024L * 1024L : config.maxStoreBytes();
        DisplayTarget target = new DisplayTarget(ctx.store(),
                config == null ? -1 : config.displayIndex());
        CollectorEngine.Options options = new CollectorEngine.Options(
                sampleSec, shotSec,
                () -> displayOverride != null ? displayOverride : target.get(),
                quality, maxBytes, displayOverride != null ? null : target,
                () -> ctx.screenshots().allowed());
        CollectorEngine engine = new CollectorEngine(ctx.store(), ctx::collectionBinding,
                new JdkSensor(),
                new RobotScreenshots(quality, config == null ? 0 : config.blurPx()), ctx.evidence(), options,
                () -> {
                    AuthState login = ctx.auth().cached();
                    return login == null ? null : login.userId();
                });
        engine.probes(probes(Platform.current(), config == null
                ? Set.of("processes", "network", "gpu") : config.collectors()), null);
        return engine;
    }

    static List<Probe> probes(Platform platform, Set<String> enabled) {
        List<Probe> out = new ArrayList<>();
        if (enabled.contains("processes")) {
            out.add(new ProcessProbe(platform, 60));
        }
        if (enabled.contains("network")) {
            out.add(new NetworkProbe(platform, 30));
        }
        if (enabled.contains("gpu")) {
            out.add(new GpuProbe(platform, 30));
        }
        if (enabled.contains("location")) {
            out.add(new LocationProbe(platform, 900));
        }
        return out;
    }

    public static DisplayTarget displayTarget(AppContext ctx) throws IOException {
        return new DisplayTarget(ctx.store(),
                ctx.config() == null ? -1 : ctx.config().displayIndex());
    }
}
