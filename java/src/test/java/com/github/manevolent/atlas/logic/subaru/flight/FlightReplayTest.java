package com.github.manevolent.atlas.logic.subaru.flight;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;

import static com.github.manevolent.atlas.logic.subaru.flight.Flight.*;
import static com.github.manevolent.atlas.logic.subaru.flight.Flight.Channel.*;
import static com.github.manevolent.atlas.logic.subaru.flight.FlightReplay.*;
import static org.junit.jupiter.api.Assertions.*;

class FlightReplayTest {
    @TempDir Path dir;
    static Frame point(long t, double rpm, double diff) {
        double[] v = Flight.empty();
        v[RPM.ordinal()] = rpm; v[MAP.ordinal()] = 220; v[TPS.ordinal()] = 5;
        v[DIFF.ordinal()] = diff; v[BLEND.ordinal()] = 72;
        return new Frame(t,v);
    }
    private static Capture capture(List<Frame> frames) {
        return new Capture("Test",FlightIO.digest(new byte[]{1}),Source.SYNTHETIC,"Test data",frames);
    }
    private static Capture steady(double dip) {
        var frames = new ArrayList<Frame>();
        for (int i=0; i<=2500; i+=10) frames.add(point(i,4000,i>=400 && i<500 ? dip : 400));
        return capture(frames);
    }
    private static Rom rom(String id) throws IOException {
        return Rom.read(Path.of(System.getenv("STI_ROM_DIR"),id+".hex"));
    }
    @Test void rejectsInvalidRomAndNonfiniteSamples() {
        assertThrows(IOException.class, () -> new Rom(new byte[1 << 20]));
        assertThrows(IllegalArgumentException.class, () -> point(0, Double.POSITIVE_INFINITY, 0));
    }
    @Test void noApparentDipAcrossUnobservedTime() {
        var s = new FlightIO.Session(capture(List.of(point(0,2200,400),point(900,650,400))));
        var events = FlightEvents.find(s);
        assertTrue(events.stream().anyMatch(e -> e.title().equals("Recording gap")));
        assertFalse(events.stream().anyMatch(e -> e.title().equals("RPM dip")));
    }
    @Test void clipTimeAndProvenanceArePreservedWithoutOutOfWindowTriggers() throws Exception {
        var s = new FlightIO.Session(steady(240),405L,"Between samples");
        var whole = s.slice(0,s.capture().size()-1);
        assertEquals(405L,whole.triggerMs());
        assertNull(s.slice(0,39).triggerMs());
        assertNull(s.slice(42,160).triggerMs());
        var part = s.slice(10,55);
        Path path = dir.resolve("trace.flight");
        FlightIO.write(path,part);
        var reopened = FlightIO.read(path);
        assertEquals(part.triggerMs(),reopened.triggerMs());
        assertEquals(part.capture().source(),reopened.capture().source());
        assertEquals(100,reopened.capture().at(0).ms());
        assertEquals(240,reopened.capture().at(34).get(DIFF));
        assertTrue(Double.isNaN(reopened.capture().at(34).get(K1)));
        assertThrows(FileAlreadyExistsException.class,() -> FlightIO.write(path,s));
        assertEquals(46,FlightIO.read(path).capture().size());
    }
    @Test void importsStandardAndCylinderCsvAndDoesNotTreatResetAsRollover() throws Exception {
        var path = dir.resolve("ssm.csv");
        String header = "utc,elapsed_s,rpm,map_psia,afr,roughness_cyl1\n";
        Files.writeString(path,header+"x,0,3000,14.7,14.7,255\nx,0.05,3050,15,14,0\nx,0.1,3100,15,14,1\n");
        var s = FlightIO.read(path);
        assertEquals(101.3529,s.capture().at(0).get(MAP),.001);
        assertEquals(1,s.capture().at(0).get(LAMBDA));
        assertEquals(1,FlightEvents.find(s).stream().filter(e -> e.title().contains("increased")).count());
        assertEquals(1,FlightEvents.find(s).stream().filter(e -> e.title().contains("reset")).count());
        for (String bad : List.of("x,0,3000,14,12,256\n","x,0,3000,14,12,1\nx,0,3500,14,12,1\n",
                "x,0,NaN,14,12,0\n","x,0,3000\n")) {
            Files.writeString(path,header+bad);
            assertThrows(IOException.class,() -> FlightIO.read(path));
        }
    }
    @Test void decodesWrappedRingAndDoesNotMoveBetweenFrameTrigger() throws Exception {
        var recorder = new RecorderCpu();
        for (int tick=1; tick<=400; tick++) recorder.step(4000+tick,200,.81f,0,380,0,tick==213?4:0);
        var box = BlackBox.decode("sim",recorder.bytes());
        assertTrue(box.frozen());
        assertEquals(213,box.triggerTick());
        assertEquals(1030,box.triggerMs());
        assertEquals(16,box.capture().size());
        assertEquals(4110,box.capture().at(0).get(RPM));
        assertEquals(4260,box.capture().at(15).get(RPM));
        assertTrue(box.capture().frames().stream().noneMatch(f -> f.get(FAULTS)!=0));
        var raw = recorder.bytes();
        raw[19]=16;
        assertThrows(IOException.class,() -> BlackBox.decode("invalid",raw));
        assertThrows(IOException.class,() -> BlackBox.decode("invalid",new byte[535]));
    }
    @Test void canFreezeBeforeFirstSample() throws Exception {
        var recorder = new RecorderCpu();
        for (int tick=1; tick<=60; tick++) recorder.step(4000,200,.81f,0,380,0,tick==2?0x10:0);
        var box = BlackBox.decode("test",recorder.bytes());
        assertEquals(5,box.capture().size());
        assertEquals(-80,box.triggerMs());
        assertEquals(4,box.reason());
    }

    @Test @EnabledIfEnvironmentVariable(named="STI_ROM_DIR",matches=".+")
    void pressureRecoverySeparatesActiveAndLatchedBits() throws Exception {
        for (String id : IDS) {
            var rom = rom(id);
            var r = run(steady(200),400,rom,Scenario.PRESSURE,0);
            assertEquals(420,r.triggerAt());
            assertEquals(12,r.at(450).flags());
            assertTrue(r.at(450).bCut());
            assertEquals(8,r.at(500).flags());
            assertFalse(r.at(500).bCut());
            assertTrue(r.snapshot().frozen());
            assertEquals(8,r.snapshot().capture().frames().getLast().get(FAULTS));
            assertThrows(IOException.class,()->run(steady(640),400,rom,Scenario.PRESSURE,0));
            assertThrows(IOException.class,()->run(steady(400),2300,rom,Scenario.PRESSURE,180));
            assertThrows(IOException.class,()->run(steady(400),2500,rom,Scenario.CORRECTION,180));
        }
    }

    @Test @EnabledIfEnvironmentVariable(named="STI_ROM_DIR",matches=".+")
    void standaloneReportEscapesNamesAndEmbedsReproducibleInputsWithoutRom() throws Exception {
        var base = FlightDemo.example().capture();
        var capture = new Capture("</script><b>Example</b>",base.sha256(),base.source(),base.notes(),base.frames());
        var s = new FlightIO.Session(capture);
        var rom = rom("AE5R100V");
        var r = run(capture,4800,rom,Scenario.PRESSURE,180);
        Path file=dir.resolve("report.html");
        FlightReport.write(file,s,r);
        var html = Files.readString(file);
        assertFalse(html.contains(capture.name()));
        assertFalse(html.contains("__ATLAS_JSON__"));
        String marker = "id=\"payload\">";
        int begin = html.indexOf(marker)+marker.length();
        var data = com.google.gson.JsonParser.parseString(html.substring(begin,html.indexOf("</script>",begin))).getAsJsonObject();
        assertEquals(capture.name(),data.get("name").getAsString());
        assertEquals(rom.sha256(),data.get("romSha").getAsString());
        assertTrue(data.get("rom").getAsString().length()<12);
        var decoded = Base64.getDecoder();
        assertArrayEquals(r.box(),decoded.decode(data.get("box").getAsString()));
        Path inputs = dir.resolve("input.flight");
        Files.write(inputs,decoded.decode(data.get("clip").getAsString()));
        var reopened = FlightIO.read(inputs);
        var repeated = run(reopened.capture(),r.anchor(),rom,r.scenario(),r.lossKpa());
        assertEquals(r.points(),repeated.points());
        assertArrayEquals(r.box(),repeated.box());
        assertThrows(FileAlreadyExistsException.class,()->FlightReport.write(file,s,r));
    }

    @Test @EnabledIfEnvironmentVariable(named="STI_ROM_DIR",matches=".+")
    void fullReplayKeepsObservedInputsAndBothPassesSeparate() throws Exception {
        Capture input = steady(400);
        for (String id : IDS) {
            var rom = rom(id);
            String digest = rom.sha256();
            var r = run(input,1200,rom,Scenario.PRESSURE,180);
            assertEquals(400,input.at(160).get(DIFF));
            assertEquals(400,r.at(1600).aDiff(),.02);
            assertEquals(220,r.at(1600).bDiff(),.02);
            assertTrue(r.at(1600).aBaseMs()>0);
            assertEquals(0,r.at(1600).bBaseMs());
            assertTrue(r.engineSteps()>r.referenceSteps());
            assertTrue(r.recorderSteps()>0);
            var copy = r.box(); copy[0] = 0;
            assertArrayEquals(r.box(),run(input,1200,rom,Scenario.PRESSURE,180).box());
            var b = run(input,1200,rom,Scenario.BLEND,180);
            assertEquals(0,b.snapshot().reason());
            assertEquals(b.at(1200).stockTiming(),b.at(1200).bTiming(),.01);
            assertTrue(b.at(1200).aBaseMs() > b.at(1200).bBaseMs());
            var k = run(input,1200,rom,Scenario.CORRECTION,180);
            assertEquals(1200,k.triggerAt());
            assertEquals(1,k.snapshot().reason());
            assertTrue(k.points().stream().allMatch(f -> f.aTiming()==f.bTiming()));
            assertEquals(digest,rom.sha256());
            Path csv=dir.resolve(id+".csv");
            writeCsv(csv,r);
            var lines = Files.readAllLines(csv);
            assertEquals(r.points().size()+1,lines.size());
            assertTrue(lines.get(1).contains(id+",PRESSURE,180,SYNTHETIC,"));
            assertTrue(lines.stream().allMatch(l -> l.split(",",-1).length == lines.getFirst().split(",").length));
        }
    }
}
