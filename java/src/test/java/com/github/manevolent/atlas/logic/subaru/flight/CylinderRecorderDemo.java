package com.github.manevolent.atlas.logic.subaru.flight;

import com.github.manevolent.atlas.protocol.obdx.StiCylinderWatch;
import com.github.manevolent.atlas.protocol.obdx.StiDemo;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;

/** Generates a synthetic, port-free SSM2 clip using the actual grouped decoder and recorder. */
public final class CylinderRecorderDemo {
    public static void main(String[] args) throws IOException {
        if (args.length != 1) throw new IllegalArgumentException("Specify one output directory");
        System.out.println(write(Files.createDirectories(Path.of(args[0]))));
    }

    static Path write(Path dir) throws IOException {
        int[] time = {0};
        String id = "AE5R200V";
        var poller = StiCylinderWatch.open(cmd -> cmd.equals("ATAL") ? "OK" : reply(time[0]), id);
        var recorder = new CylinderRecorder(dir.resolve("Cylinder-watch-demo.csv"), id, Flight.Source.SYNTHETIC);
        try (recorder) {
            for (time[0] = 0; time[0] <= 10_000; time[0] += 50) recorder.accept(time[0], poller.sample());
        }
        if (recorder.savedCount() != 1) throw new IOException(recorder.status());
        return recorder.latestPath();
    }

    private static String reply(int ms) {
        // Scripted acceleration and lift, followed by an ECU counter reset.
        double t = ms / 1000.0;
        double load = Math.clamp(Math.min((t - 1.8) / 1.6, (7.3 - t) / 0.3), 0, 1);
        int rpm = (int) (1800 + 300 * Math.min(t, 2) + 760 * Math.max(0, Math.min(t - 2, 5))
                - 1000 * Math.max(0, t - 7));
        int map = (int) (72 + 155 * load + 3 * Math.sin(t * 3));
        int cyl4 = ms < 6000 || ms >= 8500 ? 0 : ms < 6250 ? 1 : ms < 6700 ? 2 : 3;
        byte[] response = ByteBuffer.allocate(17)
                .put((byte) 0xE8).putShort((short) (rpm * 4))
                .put((byte) map).put((byte) 99).put((byte) (37 + load * 210))
                .put((byte) (63 + 5 * load)).put((byte) 130)
                .putShort((short) (rpm * map / 51)).put((byte) (9 + load * 33))
                .put((byte) (184 - 28 * load)).put((byte) (128 - 22 * load))
                .put((byte) 0).put((byte) 0).put((byte) 0).put((byte) cyl4).array();
        return StiDemo.formatIsoTpFrames(response);
    }
}
