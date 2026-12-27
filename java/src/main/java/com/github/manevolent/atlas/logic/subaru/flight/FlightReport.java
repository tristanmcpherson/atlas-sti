package com.github.manevolent.atlas.logic.subaru.flight;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.io.*;
import java.nio.file.*;
import java.util.*;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.StandardOpenOption.CREATE_NEW;

/** Portable offline replay. All exports are derived from one immutable result. */
public final class FlightReport {
    private FlightReport() {}

    public static void write(Path output, FlightIO.Session s, FlightReplay.Result r) throws IOException {
        Flight.Capture c = s.capture();
        if (!c.sha256().equals(r.sourceDigest()) || c.source() != r.source())
            throw new IOException("Selected input and replay result do not match.");
        String template;
        try (var in = FlightReport.class.getResourceAsStream("/sti/flight-report.html")) {
            if (in == null) throw new IOException("Missing replay report template.");
            template = new String(in.readAllBytes(),UTF_8);
        }
        Path stage = Files.createTempDirectory("atlas-case-");
        Path clip = stage.resolve("inputs.flight"), csv = stage.resolve("model.csv");
        try {
            int first = c.nearest(r.points().getFirst().sourceMs());
            int last = c.nearest(r.points().getLast().sourceMs());
            if (c.at(last).ms() < r.last() && last+1 < c.size()) last++;
            FlightIO.write(clip, s.slice(first,last));
            FlightReplay.writeCsv(csv, r);
            var root = new JsonObject();
            root.addProperty("name",c.name());
            root.addProperty("source",c.source().label);
            root.addProperty("sourceSha",c.sha256());
            root.addProperty("notes",c.notes());
            root.addProperty("assumptions",r.assumptions());
            root.addProperty("rom",r.rom().id());
            root.addProperty("romSha",r.rom().sha256());
            root.addProperty("scenario",r.scenario().name());
            root.addProperty("scenarioLabel",r.scenario().label);
            root.addProperty("loss",r.lossKpa());
            root.addProperty("anchor",r.anchor());
            root.addProperty("trigger",r.snapshot().reason()==0 ? null : Long.valueOf(r.triggerAt()));
            root.addProperty("cut",r.firstCut()<0 ? null : Long.valueOf(r.firstCut()));
            root.addProperty("reason",r.snapshot().title());
            root.addProperty("frozen",r.snapshot().frozen());
            root.addProperty("frames",r.snapshot().capture().size());
            root.addProperty("steps",r.engineSteps()+r.referenceSteps()+r.recorderSteps());
            root.addProperty("recorderSha",RecorderCpu.CODE_SHA256);
            root.addProperty("boxSha",r.snapshot().capture().sha256());
            root.addProperty("clip",Base64.getEncoder().encodeToString(Files.readAllBytes(clip)));
            root.addProperty("csv",Base64.getEncoder().encodeToString(Files.readAllBytes(csv)));
            root.addProperty("box",Base64.getEncoder().encodeToString(r.box()));
            JsonArray rows = new JsonArray();
            for (var p : r.points()) {
                var a = new JsonArray();
                for (double v : new double[]{p.ms()-r.anchor(),p.rpm(),p.map(),p.aDiff(),p.bDiff(),p.aBaseMs(),p.bBaseMs(),
                        p.aTiming(),p.bTiming(),p.stockTiming(),p.fbkc(),p.sourceMs(),p.aCut()?1:0,p.bCut()?1:0})
                    a.add(v);
                rows.add(a);
            }
            root.add("rows",rows);
            // Gson's default HTML escaping prevents user-provided labels from closing the JSON element.
            Files.writeString(output,template.replace("__ATLAS_JSON__",new Gson().toJson(root)),UTF_8,CREATE_NEW);
        } finally {
            Files.deleteIfExists(clip); Files.deleteIfExists(csv); Files.deleteIfExists(stage);
        }
    }

    /** Batch mode uses the same UI defaults and takes an optional explicit source time in ms. */
    public static void run(String[] args) throws IOException {
        if (args.length < 4 || args.length > 5)
            throw new IOException("Usage: --report input.flight reference.hex output.html [elapsed_ms]");
        var s = FlightIO.read(Path.of(args[1]));
        var rom = FlightReplay.Rom.read(Path.of(args[2]));
        long ms = args.length == 5 ? Long.parseLong(args[4]) : FlightEvents.focus(s,FlightEvents.find(s)).ms();
        var result = FlightReplay.run(s.capture(),ms,rom,FlightReplay.Scenario.PRESSURE,180);
        write(Path.of(args[3]),s,result);
    }
}
