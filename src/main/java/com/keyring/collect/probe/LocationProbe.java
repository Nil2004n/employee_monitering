package com.keyring.collect.probe;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Device location from the operating system's own location service, only when
 * switched on in configuration. The OS permission decides: refusal is reported
 * as DENIED. No IP lookup or other third-party service is contacted by this
 * code.
 *
 * <p>Windows uses System.Device.Location; Linux uses the GeoClue example
 * client when installed; macOS needs a signed native app and is unsupported.
 */
public final class LocationProbe implements Probe {
    private static final Pattern GEOCLUE = Pattern.compile(
            "Latitude:\\s*(-?[\\d.]+).*?Longitude:\\s*(-?[\\d.]+).*?Accuracy:\\s*([\\d.]+)",
            Pattern.DOTALL);
    private static final String WINDOWS_SCRIPT =
            "Add-Type -AssemblyName System.Device;"
                    + "$w=New-Object System.Device.Location.GeoCoordinateWatcher;"
                    + "$null=$w.TryStart($false,[TimeSpan]::FromSeconds(10));"
                    + "for($i=0;$i -lt 50 -and $w.Position.Location.IsUnknown"
                    + " -and $w.Permission -ne 'Denied';$i++){Start-Sleep -Milliseconds 200};"
                    + "if($w.Permission -eq 'Denied'){'DENIED';exit};"
                    + "$p=$w.Position;if($p.Location.IsUnknown){'UNKNOWN';exit};"
                    + "$c=[Globalization.CultureInfo]::InvariantCulture;"
                    + "'FIX '+$p.Location.Latitude.ToString($c)+' '+$p.Location.Longitude.ToString($c)"
                    + "+' '+$p.Location.HorizontalAccuracy.ToString($c)+' '+$p.Timestamp.ToString('o')";

    private final Platform platform;
    private final int intervalSec;

    public LocationProbe(Platform platform, int intervalSec) {
        this.platform = platform;
        this.intervalSec = intervalSec;
    }

    @Override
    public String kind() {
        return "location";
    }

    @Override
    public int intervalSec() {
        return intervalSec;
    }

    @Override
    public Result read() {
        try {
            return switch (platform.os()) {
                case WINDOWS -> windows();
                case LINUX -> geoclue();
                default -> Result.unsupported("location is not implemented on this system "
                        + "(macOS requires a signed native application)");
            };
        } catch (IOException | RuntimeException e) {
            return Result.failed(null, "location failed: " + e.getMessage());
        }
    }

    private Result windows() throws IOException {
        String source = "windows-location-service";
        Platform.Output o = platform.run(List.of("powershell.exe", "-NoProfile",
                "-NonInteractive", "-Command", WINDOWS_SCRIPT), 30);
        String text = o.text().strip();
        if (text.equals("DENIED")) {
            return Result.denied(source, "location permission is off for this user or device");
        }
        String[] f = text.split(" ");
        if (o.exit() != 0 || f.length != 5 || !f[0].equals("FIX")) {
            return Result.failed(source, "no position fix available");
        }
        return fix(source, f[1], f[2], f[3], f[4]);
    }

    private Result geoclue() throws IOException {
        Path client = platform.root().resolve("usr/libexec/geoclue-2.0/demos/where-am-i");
        if (!Files.isExecutable(client)) {
            return Result.unsupported("GeoClue client not installed (package geoclue-2-demo)");
        }
        String source = "geoclue";
        Platform.Output o = platform.run(List.of(client.toString(), "-t", "10"), 20);
        Matcher m = GEOCLUE.matcher(o.text());
        if (m.find()) {
            return fix(source, m.group(1), m.group(2), m.group(3), null);
        }
        String lower = o.text().toLowerCase();
        return lower.contains("denied") || lower.contains("not authorized")
                ? Result.denied(source, "the location service refused this application")
                : Result.failed(source, "no position fix (the service may be disabled or denied)");
    }

    private static Result fix(String source, String lat, String lon, String accuracy, String at) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("latitude_deg", Double.parseDouble(lat));
        data.put("longitude_deg", Double.parseDouble(lon));
        double metres = Double.parseDouble(accuracy);
        data.put("accuracy_m", Double.isNaN(metres) ? null : metres);
        data.put("fix_at", at); // null: the source does not report it
        data.put("permission", "granted");
        return Result.ok(source, data, null);
    }
}
