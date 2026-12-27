package com.github.manevolent.atlas.ui.component.sti.flight;

import com.github.manevolent.atlas.logic.subaru.balance.CrankBalance;
import com.github.manevolent.atlas.logic.subaru.balance.CrankBalance.*;
import com.github.manevolent.atlas.logic.subaru.flight.CrankCpu;
import com.github.manevolent.atlas.logic.subaru.flight.CrankRing;
import com.github.manevolent.atlas.ui.component.sti.flight.Scope.*;

import javax.swing.*;
import java.awt.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.List;
import static com.github.manevolent.atlas.ui.component.sti.flight.Style.*;

/** Crank inputs have their own clock and source identity. Never infer edges from logged RPM. */
final class BalanceView extends JPanel {
    final Scope scope = new Scope();
    private final FlightRecorder app;
    private final JPanel side = side(), plot = panel(new BorderLayout(), INSET);
    private final JButton export = button("Export CSV…",this::save);
    private final JComboBox<String> demo, view;
    private Capture reference, run;
    private Report report;
    private Report frozen;
    private CrankRing.Result ringA, ringB;
    private String ringError;
    private boolean ringFiles;
    private CrankCpu.Report cpu;
    private String cpuError;
    private boolean updating;
    private int version;
    private int lastDemo = 5;

    BalanceView(FlightRecorder app) {
        super(new BorderLayout(0,10)); setOpaque(false);
        this.app = app;
        var top = panel(new BorderLayout(),null);
        demo = combo(new String[]{"Imported pair","Control","Weaker #1","Weaker #2","Weaker #3","Weaker #4"},this::selectDemo);
        updating = true;
        demo.setSelectedIndex(lastDemo);
        updating = false;
        view = combo(new String[]{"Crank response","Factory RPM","Factory windows","48-cycle buffer"}, this::selectView);
        top.add(row(cap("TEST"),demo,button("Open pair…",this::load),view),BorderLayout.WEST);
        top.add(row(button("Save edges…",this::saveEdges),export),BorderLayout.EAST);
        add(top,BorderLayout.NORTH);
        var body = panel(new BorderLayout(12,0),null);
        body.add(plot); body.add(scroll(side),BorderLayout.EAST);
        add(body);
    }
    private void selectView(String item) {
        if (updating) return;
        if (ringFiles && !"48-cycle buffer".equals(item)) {
            updating=true; view.setSelectedIndex(3); updating=false;
            app.warn("This pair contains only 30° intervals. Open raw edges for the full traces."); return;
        }
        evaluate();
    }
    private void selectDemo(String s) {
        if (updating) return;
        if (demo.getSelectedIndex() == 0) {
            updating = true; demo.setSelectedIndex(lastDemo); updating=false;
            load(); return;
        }
        lastDemo = demo.getSelectedIndex();
        set(CrankBalance.demoReference(),CrankBalance.demoRun(lastDemo-1));
        evaluate();
    }
    private void set(Capture a, Capture b) {
        reference = a; run = b; report = null; ringFiles=false;
        frozen = null; ringA = ringB = null; ringError = null; invalidateCpu();
    }
    private record Pair(Capture a, Capture b, CrankRing.Result left, CrankRing.Result right) {}
    private void load() {
        Path first = app.choose(false,"1 of 2   /   Open matched crank reference",null,"csv","cring");
        if (first == null) return;
        boolean rings = first.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".cring");
        Path second = app.choose(false,"2 of 2   /   Open comparison run",null,rings ? "cring" : "csv");
        if (second == null) return;
        app.job("Reading synchronized edges", () -> {
                    if (!rings) return new Pair(CrankBalance.read(first),CrankBalance.read(second),null,null);
                    var a = CrankRing.read(first); var b = CrankRing.read(second);
                    return new Pair(a.capture(),b.capture(),a,b);
                },
                pair -> {
                    set(pair.a,pair.b);
                    ringFiles=rings; ringA=pair.left; ringB=pair.right;
                    updating = true;
                    demo.setSelectedIndex(0); lastDemo = 0; view.setSelectedIndex(rings?3:0);
                    updating = false;
                    app.select(2);
                });
    }

    void invalidateCpu() { version++; cpu = null; cpuError = null; }
    private record Computed(Report report, CrankCpu.Report cpu, String reason) {}
    private record BufferResult(CrankRing.Result a, CrankRing.Result b, Report comparison, String error) {}
    private void buffer() {
        if (frozen != null || ringError != null) { render(); return; }
        int token = ++version;
        var left = reference; var right = run; var loadedA = ringA; var loadedB = ringB;
        empty("Replaying 30° intervals in SH-2E…");
        side.removeAll(); side.revalidate(); side.repaint(); export.setEnabled(false);
        app.job("Reading the final 48 cycles",() -> {
            try {
                var a = loadedA != null ? loadedA : CrankRing.run(left);
                var b = loadedB != null ? loadedB : CrankRing.run(right);
                return new BufferResult(a,b,CrankBalance.compare(a.capture(),b.capture()),null);
            } catch (IOException e) { return new BufferResult(null,null,null,e.getMessage()); }
        }, r -> {
            if (token != version) return;
            ringA=r.a; ringB=r.b; frozen=r.comparison; ringError=r.error;
            render();
        });
    }
    void evaluate() {
        if (run == null) set(CrankBalance.demoReference(),CrankBalance.demoRun(4));
        app.describe(run.synthetic() ? "SYNTHETIC" : "EDGE FILES",
                run.synthetic() && lastDemo != 0 ? "EJ257    /    36-2-2-2 crank pattern    /    250 ns ticks" :
                        reference.name()+"    →    "+run.name(),run.synthetic() ? ORANGE : CYAN);
        if (view.getSelectedIndex()==3) { buffer(); return; }
        if (report != null && (cpu != null || cpuError != null || app.rom() == null)) { render(); return; }
        Capture a = reference, b = run;
        var rom = app.rom();
        int token = ++version;
        export.setEnabled(false);
        empty("Matching cycles and replaying crank edges…");
        side.removeAll(); side.revalidate(); side.repaint();
        app.job("Comparing crank response", () -> {
            Report r = CrankBalance.compare(a,b);
            if (rom == null || !r.usable()) return new Computed(r,null,null);
            try { return new Computed(r,CrankCpu.run(rom.image(),rom.id(),b),null); }
            catch (IOException | IllegalArgumentException ex) { return new Computed(r,null,ex.getMessage()); }
        }, computed -> {
            if (token != version) return;
            report = computed.report; cpu = computed.cpu; cpuError = computed.reason;
            render();
        });
    }
    private void empty(String text) {
        plot.removeAll();
        var label = label(text,15,DIM,false);
        label.setHorizontalAlignment(SwingConstants.CENTER); plot.add(label);
        plot.revalidate(); plot.repaint();
    }
    private void render() {
        boolean buffer = view.getSelectedIndex()==3;
        Report report = buffer ? frozen : this.report;
        if (buffer && ringError != null) {
            empty("Recorder needs a complete synchronized pair.");
            side.removeAll(); push(side,paragraph(ringError,ORANGE),10); side.revalidate(); side.repaint();
            app.warn(ringError); export.setEnabled(false); return;
        }
        if (report == null) return;
        side.removeAll(); scope.pause();
        push(side,cap(run.synthetic() ? "SYNTHETIC COMPARISON" : "REFERENCE COMPARISON"),7);
        var flagged = report.cylinders().stream().filter(Cylinder::flagged).toList();
        String title = !report.usable() ? "Result withheld" : flagged.isEmpty() ? "No persistent shift" :
                flagged.size() == 1 ? "Cylinder " + flagged.getFirst().number() + " shifted" : "Multiple shifts";
        push(side,label(title,20,flagged.isEmpty() && report.usable() ? CYAN : ORANGE,true),5);
        if (!report.usable()) {
            push(side,paragraph(report.message(),FG),12);
            empty("A matched pair is required.");
            app.warn(report.message());
            export.setEnabled(false);
        } else {
            push(side,label(report.matchedCycles()+" of "+report.totalCycles()+" cycles matched",13,DIM,false),12);
            push(side,divider(),10);
            push(side,cap("MEDIAN CHANGE   ±   SPREAD   /   bp"),7);
            for (var c : report.cylinders()) {
                line(side,"Cylinder "+c.number()+(c.flagged()?"   •":""),fmt("%+.2f  ±  %.2f",c.deltaBp(),c.spreadBp()),CYL[c.number()-1]);
            }
            push(side,paragraph("100 bp is 1% of cycle speed. The change is relative to the matching reference. It does not measure torque or power.",DIM),12);
            push(side,divider(),10);
            if (buffer) {
                push(side,cap(ringFiles ? "FROZEN INTERVALS" : "BENCH RECORDER   /   SH-2E"),8);
                line(side,"Retained cycles","48 × 24 slots",FG);
                line(side,"RAM + stack","2,328 + 20 B",FG);
                if (!ringFiles) line(side,"Max steps / interval",ringB.maxStepsPerEdge()+" of "+CrankRing.MAX_INSTRUCTIONS,CYAN);
                push(side,paragraph("Only 30° intervals survive the freeze. The first timestamp anchors the ring. Boundary cycles are excluded from the comparison.",DIM),8);
                push(side,button("Save frozen buffers…",this::saveBuffers),8);
            } else {
                push(side,cap("STOCK SH-2E   /   " + (app.rom()==null ? "NO ROM" : app.rom().id())),8);
                line(side,"Input edges",fmt("%,d",run.edges().size()),FG);
                if (cpu != null) {
                    line(side,"RPM samples",fmt("%,d",cpu.samples().size()),FG);
                    line(side,"90° windows",fmt("%,d",cpu.windows().size()),FG);
                    line(side,"Instructions",fmt("%,d",cpu.steps()),FG);
                    line(side,"Max RPM error",fmt("%.6f",cpu.maxRpmError()),CYAN);
                    push(side,paragraph("Error compares the stock 180° calculation with arithmetic on the same timestamps. Cam phase comes from the file.",DIM),8);
                } else {
                    push(side,paragraph(cpuError == null ? "Load a verified ROM for the factory decoder." : cpuError,ORANGE),8);
                }
            }
            int chart = buffer ? 0 : view.getSelectedIndex();
            if (chart != 0 && cpu == null) {
                empty("Factory trace unavailable. See the comparison panel.");
                export.setEnabled(false);
            } else {
                plot.removeAll(); plot.add(scope);
                if (chart == 0) response(report);
                else if (chart == 1) speeds();
                else windows();
                export.setEnabled(true);
            }
            app.message(buffer ? "Bench recorder   /   Final 48 cycles, 250 ns ticks. Host-side comparison runs after decoding the frozen memory." : switch (chart) {
                case 1 -> "Isolated factory tooth decoder and 180° speed routine. Both curves use the same timestamps.";
                case 2 -> "Factory 90° sector speeds and delayed positive differences. These are preprocessing terms, not misfire counts.";
                default -> "Each curve uses its own firing event in the indicated cycle. Matched by speed and acceleration. 1 bp = 0.01% of cycle speed.";
            });
        }
        push(side,button("Input & method",this::method),0);
        side.revalidate(); side.repaint(); plot.revalidate(); plot.repaint();
    }
    private void response(Report report) {
        var samples = report.samples();
        int n = samples.size()/4;
        long[] ts = new long[n];
        Arrays.setAll(ts,i -> Math.round(1000*samples.get(4*i).seconds()));
        var lanes = new ArrayList<Lane>();
        for (int index=0; index<4; index++) {
            int offset=index, cyl=samples.get(index).cylinder();
            var curve = Curve.of("Δ", CYL[cyl-1],n,i -> samples.get(i*4+offset).deltaBp());
            lanes.add(new Lane("Cylinder "+cyl,"bp",2,true,curve));
        }
        scope.show(ts,lanes,List.of(),ts[n*3/4],180,null);
    }
    private void speeds() {
        var samples = cpu.samples();
        int n = samples.size();
        long[] ts = samples.stream().mapToLong(s -> Math.round(1000*s.seconds())).toArray();
        List<Lane> lanes = List.of(new Lane("Crank speed","rpm",3,false,
                        Curve.of("Factory",CYAN,n,i -> samples.get(i).rpm()),
                        Curve.of("Arithmetic",BLUE,n,i -> samples.get(i).analyticalRpm())),
                new Lane("Error","milli-rpm",3,true,Curve.of("Error",PURPLE,n,
                        i -> (samples.get(i).rpm()-samples.get(i).analyticalRpm())*1000)),
                new Lane("Stock phase","°",0,true,Curve.of("Phase",ORANGE,n,i -> samples.get(i).phaseDeg())));
        scope.show(ts,lanes,List.of(),ts[n*3/4],50,null);
        scope.window(scope.cursor(),250);
    }
    private void windows() {
        var samples = cpu.windows();
        int n = samples.size();
        long[] ts = samples.stream().mapToLong(s -> Math.round(1000*s.seconds())).toArray();
        List<Lane> lanes = List.of(
                new Lane("Sector speed","rpm",2,false,Curve.of("Sector",CYAN,n,i -> samples.get(i).rpm())),
                new Lane("Positive rise","rpm",2,true,Curve.of("Lag 2",ORANGE,n,i -> samples.get(i).riseRpm())),
                new Lane("Prior rise","rpm",2,true,Curve.of("Lag 4",PURPLE,n,i -> samples.get(i).priorRiseRpm())));
        scope.show(ts,lanes,List.of(),ts[n*3/4],180,null); scope.window(scope.cursor(),600);
    }
    private void method() {
        var info = new JTextArea("Reference   "+reference.name()+"\nRun         "+run.name()+"\n\n"+"""
                Pair recordings with the same flywheel, pickup pattern, operating
                conditions and phase reference. Use a verified healthy reference.
                Edges need synchronized 720° phase from cylinder 1 firing TDC.
                Neither a standard RPM log nor SSM2 counts contain these edges.

                The host compares crank-speed response against similar cycles.
                Median change is in basis points of cycle speed, with robust
                spread (1.4826 × median absolute deviation). A repeatable shift
                does not identify a failed part. Acceleration, drivetrain and
                trigger geometry can all affect it. The plotted timestamp is
                the start of that cycle. CSV preserves individual event times.

                With a compatible grid, stock SH-2E code separately decodes the
                36-2-2-2 pattern, computes 180° RPM and 90° sector speeds, and
                preprocesses positive speed changes. No final misfire decision
                is inferred. A demo alters synthetic impulses only.
                """);
        info.setEditable(false); info.setFont(mono(13)); info.setRows(22); info.setColumns(71);
        JOptionPane.showMessageDialog(this,new JScrollPane(info),"Crank response",JOptionPane.PLAIN_MESSAGE);
    }
    private void saveEdges() {
        var a = reference; var b = run;
        int pick = JOptionPane.showOptionDialog(this,"Which edge stream should be saved?","Save raw edges",
                JOptionPane.DEFAULT_OPTION,JOptionPane.QUESTION_MESSAGE,null,new String[]{"Reference","Run","Cancel"},"Run");
        if (pick == 0 || pick == 1) app.save(pick==0?"reference.csv":"run.csv",p -> CrankBalance.write(p,pick==0?a:b));
    }
    private void saveBuffers() {
        var a=ringA; var b=ringB;
        int pick=JOptionPane.showOptionDialog(this,"Choose a 48-cycle memory image.","Save .cring",
                JOptionPane.DEFAULT_OPTION,JOptionPane.QUESTION_MESSAGE,null,new String[]{"Reference","Run","Cancel"},"Run");
        if (pick==0 || pick==1) app.save(pick==0?"reference.cring":"run.cring",p -> CrankRing.write(p,pick==0?a:b));
    }
    private void save() {
        boolean buffer = view.getSelectedIndex()==3;
        int pick = buffer ? 0 : view.getSelectedIndex();
        var r = buffer ? frozen : report; var oem = cpu;
        String prefix = (run.synthetic() ? "synthetic-" : "") + (oem == null || pick == 0 ? "" : oem.calibrationId()+"-");
        app.save(prefix+(buffer?"frozen-":"")+List.of("balance","speed","windows").get(pick)+".csv",path -> {
            try (var w = Files.newBufferedWriter(path, StandardCharsets.UTF_8,StandardOpenOption.CREATE_NEW)) {
                if (pick == 0) {
                    w.write("cycle,seconds,rpm,cylinder,delta_bp,run_bp,reference_bp,reference_spread_bp\n");
                    for (var s : r.samples()) w.write(s.cycle()+","+s.seconds()+","+s.rpm()+","+s.cylinder()+","+s.deltaBp()+","
                            +s.runBp()+","+s.referenceBp()+","+s.referenceSpreadBp()+"\n");
                } else if (pick == 1) {
                    w.write("seconds,phase_deg,factory_rpm,analytical_rpm\n");
                    for (var s : oem.samples()) w.write(s.seconds()+","+s.phaseDeg()+","+s.rpm()+","+s.analyticalRpm()+"\n");
                } else {
                    w.write("seconds,ordinal,sector_rpm,positive_delta_lag2_rpm,positive_delta_lag4_rpm\n");
                    for (var s : oem.windows()) w.write(s.seconds()+","+s.ordinal()+","+s.rpm()+","+s.riseRpm()+","+s.priorRiseRpm()+"\n");
                }
            }
        });
    }
}
