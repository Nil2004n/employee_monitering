package com.xyz.collect;

import com.xyz.auth.AuthState;
import com.xyz.auth.SupabaseConfig;
import com.xyz.sync.AppContext;

import java.io.IOException;

/**
 * Standard engine assembly shared by the UI and {@code xyz collect}:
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
                config == null ? 0 : config.displayIndex());
        CollectorEngine.Options options = new CollectorEngine.Options(
                sampleSec, shotSec,
                () -> displayOverride != null ? displayOverride : target.get(),
                quality, maxBytes);
        return new CollectorEngine(ctx.store(), ctx::collectionBinding, new JdkSensor(),
                new RobotScreenshots(quality), ctx.evidence(), options,
                () -> {
                    AuthState login = ctx.auth().current();
                    return login == null ? null : login.userId();
                });
    }

    public static DisplayTarget displayTarget(AppContext ctx) throws IOException {
        return new DisplayTarget(ctx.store(),
                ctx.config() == null ? 0 : ctx.config().displayIndex());
    }
}
