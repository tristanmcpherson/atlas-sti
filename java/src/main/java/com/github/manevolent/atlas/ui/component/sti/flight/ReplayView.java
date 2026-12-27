package com.github.manevolent.atlas.ui.component.sti.flight;

import com.github.manevolent.atlas.logic.subaru.flight.*;
import com.github.manevolent.atlas.logic.subaru.flight.FlightReplay.*;
import com.github.manevolent.atlas.ui.component.sti.flight.Scope.*;

import javax.swing.*;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.Color;
import java.nio.file.*;
import java.util.List;
import java.util.ArrayList;
import java.util.function.ToDoubleFunction;

import static com.github.manevolent.atlas.ui.component.sti.flight.Style.*;

final class ReplayView extends JPanel {
    final Scope scope = new Scope();
    private final FlightRecorder app;
    private final JPanel side = side(), plot = panel(new BorderLayout(),INSET);
    private final JComboBox<Scenario> scenarios;
    private final JSpinner loss = new JSpinner(new SpinnerNumberModel(180,0,300,10));
    private final JButton memory = button("Save BBOX…",this::saveBox), export = button("Export CSV…",this::export);
    private final JButton report = primary("Save interactive report…",this::exportReport);
    private final JLabel placeholder = label("",16,DIM,false);
    private final JLabel lossLabel = cap("kPa");
    private Result result;
    private int version;

    ReplayView(FlightRecorder app) {
        super(new BorderLayout(0,10));
        this.app = app;
        setOpaque(false);
        scenarios = combo(Scenario.values(), choice -> {
            loss.setVisible(choice == Scenario.PRESSURE);
            lossLabel.setVisible(loss.isVisible());
            invalidateResult(); prepare();
        });
        loss.setPreferredSize(new Dimension(80,32));
        loss.addChangeListener(e -> { invalidateResult(); empty("Run the updated scenario to see the comparison."); });
        var toolbar = panel(new BorderLayout(),null);
        toolbar.add(row(cap("PASS B"),scenarios,loss,lossLabel,primary("Run replay",this::prepare)),BorderLayout.WEST);
        toolbar.add(row(button("Model details",this::details),memory,export),BorderLayout.EAST);
        add(toolbar,BorderLayout.NORTH);
        var body = panel(new BorderLayout(12,0),null);
        body.add(plot); body.add(scroll(side),BorderLayout.EAST);
        add(body);
        placeholder.setHorizontalAlignment(SwingConstants.CENTER);
        empty("Choose a running segment in Recording.");
    }

    void invalidateResult() { version++; result = null; scope.pause(); memory.setEnabled(false); export.setEnabled(false); report.setEnabled(false); }
    private void empty(String note) {
        plot.removeAll(); placeholder.setText(note); plot.add(placeholder);
        side.removeAll();
        push(side,cap("REPLAY SETUP"),10);
        push(side,paragraph("Select a point in Recording, then run a comparison using a stock 2015 reference. Each pass starts with fresh simulated RAM.",DIM),12);
        if (app.rom() == null) push(side,primary("Load reference…",app::loadReference),10);
        push(side,paragraph(((Scenario)scenarios.getSelectedItem()).description,FG),0);
        revalidate(); repaint();
    }

    void prepare() {
        if (loss.isVisible()) {
            try { loss.commitEdit(); }
            catch (java.text.ParseException invalid) {
                invalidateResult();
                empty("Enter an integer pressure loss between 0 and 300 kPa.");
                app.warn("Invalid pressure drop. The previous result was cleared.");
                return;
            }
        }
        var s = app.trace.session();
        long ms = app.trace.scope.cursor();
        var rom = app.rom();
        app.describe("SIMULATION",s.capture().name()+"    /    "+time(ms), ORANGE);
        if (result != null && result.anchor() == ms && rom == result.rom()) { status(); return; }
        invalidateResult();
        if (rom == null) {
            empty("Load an AE5R100V or AE5R200V stock reference.");
            app.warn("Replay is offline and checks the reference against the Atlas catalog."); return;
        }
        empty("Replaying two passes in SH-2E…");
        Scenario sc = (Scenario)scenarios.getSelectedItem();
        int pressure = (int)loss.getValue();
        int token = version;
        app.job("Executing reference lookup, SDF3 and recorder", () -> {
            try { return new Outcome(FlightReplay.run(s.capture(),ms,rom,sc,pressure),null); }
            catch (java.io.IOException ex) { return new Outcome(null,ex.getMessage()); }
        }, outcome -> {
            if (version != token) return;
            if (outcome.result == null) {
                empty("Cannot replay the selected segment.");
                push(side,paragraph(outcome.error, ORANGE),10);
                push(side,button("Back to recording",() -> app.select(0)),0);
                app.warn(outcome.error); return;
            }
            result = outcome.result;
            showResult();
        });
    }
    private record Outcome(Result result, String error) {}
    private Curve y(String label, Color color, ToDoubleFunction<Point> f) {
        return Curve.of(label,color,result.points().size(),i -> f.applyAsDouble(result.points().get(i)));
    }
    private void showResult() {
        Result r = result;
        memory.setEnabled(true); export.setEnabled(true); report.setEnabled(true);
        var ts = r.points().stream().mapToLong(Point::ms).toArray();
        var lanes = new ArrayList<Lane>();
        if (r.scenario() == Scenario.CORRECTION)
            lanes.add(new Lane("Recorder FBKC","°",1,true,y("Feedback",ORANGE,Point::fbkc)));
        else if (r.scenario() == Scenario.PRESSURE)
            lanes.add(new Lane("Injector ΔP","kPa",1,false,y("A",CYAN,Point::aDiff),y("B",ORANGE,Point::bDiff)));
        else lanes.add(new Lane("Modeled load","g/rev",2,false,y("Load",BLUE,Point::load)));
        lanes.add(new Lane("Base pulse","ms",3,true,y("A",CYAN,Point::aBaseMs),y("B",ORANGE,Point::bBaseMs)));
        lanes.add(new Lane("Base timing","°",2,false,y("Stock",PURPLE,Point::stockTiming),
                y("A",CYAN,Point::aTiming),y("B",ORANGE,Point::bTiming)));
        lanes.add(new Lane("Cut flag","",0,true,y("A",CYAN,p -> p.aCut()?1:0),y("B",RED,p -> p.bCut()?1:0)));
        var pins = new ArrayList<Pin>();
        pins.add(new Pin(r.anchor(),"Anchor",FG));
        var snapshot = r.snapshot();
        boolean triggered = snapshot.reason() != 0;
        if (triggered) pins.add(new Pin(r.triggerAt(),"Trigger",RED));
        long focus = triggered ? r.triggerAt() : r.anchor();
        scope.show(ts,lanes,pins,focus,10,r.anchor());
        plot.removeAll(); plot.add(scope);
        side.removeAll();
        push(side,cap("IN-MEMORY REPLAY   /   " + r.rom().id()),8);
        push(side,label(triggered ? snapshot.title() : "No recorder trigger",19,triggered ? ORANGE : FG,true),5);
        String compare = switch (r.scenario()) {
            case PRESSURE -> "B   −" + r.lossKpa() + " kPa ramp over 300 ms";
            case CORRECTION -> "B   −4° recorder input for 150 ms";
            case BLEND -> "B   10% ethanol throughout";
        };
        push(side,label("A   SDF3 baseline",13,CYAN,true),3);
        push(side,label(compare,13,ORANGE,true),12);
        push(side,divider(),10);
        if (r.scenario() == Scenario.PRESSURE) {
            long cross = r.points().stream().filter(p -> p.ms() >= r.anchor() && p.bDiff() < 310)
                    .mapToLong(Point::ms).findFirst().orElse(-1);
            if (cross >= 0) jump("B below 310 kPa", cross, DIM);
        }
        if (triggered) jump("BBOX trigger",r.triggerAt(),ORANGE);
        if (r.firstCut() >= 0) jump("B cut flag",r.firstCut(),RED);
        else line(side,"B cut flag","Off",FG);
        long aCut = r.points().stream().filter(Point::aCut).mapToLong(Point::ms).findFirst().orElse(-1);
        if (aCut >= 0) jump("A cut flag",aCut,RED); else line(side,"A cut flag","Off",CYAN);
        if (snapshot.frozen()) jump("Buffer frozen",r.first()+((long)snapshot.capture().frames().getLast().get(Flight.Channel.TICK)-1)*10,BLUE);
        else line(side,"Buffer","Open",FG);
        push(side,divider(),12);
        push(side,cap("RECORDER MEMORY"),7);
        line(side,"Stored frames",snapshot.capture().size()+" / 16",FG);
        line(side,"SH-2E instructions",fmt("%,d",r.engineSteps()+r.referenceSteps()+r.recorderSteps()),FG);
        push(side,button("Inspect 536-byte capture",this::inspect),6);
        push(side,report,12);
        push(side,paragraph("The same recorded inputs drive both passes. Modeled timing and base pulse are intermediate values. The engine response is not simulated.",DIM),6);
        push(side,paragraph("Assumptions   /   " + r.assumptions(),DIM),0);
        status(); revalidate(); repaint();
    }
    private void jump(String title, long t, Color color) {
        var b = button(title + "    " + delta(t - result.anchor()), () -> scope.seek(t));
        b.setHorizontalAlignment(SwingConstants.LEFT);
        b.setBackground(INSET); b.setForeground(color);
        push(side,b,5);
    }
    private void status() {
        app.message("A and B use SDF3 in separate memory. Stock is the unmodified power timing lookup at A’s load. Time is relative to the selected sample.");
    }
    private void details() {
        if (result == null) return;
        var r = result;
        var text = new JTextArea("Reference   " + r.rom().id()+"\n"+r.rom().sha256()+"\n\n"
                + "Source   " + app.trace.session().capture().name()+" at "+time(r.anchor())+"\n"
                + "Window   " + time(r.first())+" – "+time(r.last())+"    /    "+r.points().size()+" steps per pass\n"
                + "A and B   SDF3 default configuration\n"+r.scenario().description+"\n"+r.assumptions()+"\n\n"
                + "Original ROM   "+fmt("%,d",r.referenceSteps())+" instructions\n"
                + "Two SDF3 runs   "+fmt("%,d",r.engineSteps())+" instructions\n"
                + "AtlasMod recorder   "+fmt("%,d",r.recorderSteps())+" instructions\n\n"+"""
                The stock comparison calls 0x0BEA18 for the power timing table at A's
                estimated air load. The two simulated copies run the speed-density,
                blend and pressure code with default tables and modeled sensor ADCs.
                Base pulse comes from the patched base-IPW routine before dead time
                and enrichment. The cut logic is experimental SDF3, not a factory feature.

                The simulation holds the latest available input at each 10 ms step.
                Three modeled ticks do not establish real ECU reaction time. A gap
                over 250 ms, stopped engine or missing input breaks the window.
                The isolated AtlasMod recorder receives mapped pressure and overboost
                flags, B−A timing, feedback correction and observed lambda. Missing
                feedback, lambda, mode and slip are zero. The programs do not share RAM.
                """);
        text.setFont(mono(13)); text.setEditable(false); text.setCaretPosition(0); text.setRows(24); text.setColumns(76);
        JOptionPane.showMessageDialog(this,new JScrollPane(text),"Model and provenance",JOptionPane.PLAIN_MESSAGE);
    }
    private void inspect() {
        var snap = result.snapshot();
        var c = snap.capture();
        var modeled = new Flight.Capture("Simulated " + result.rom().id() + " BBOX",c.sha256(),Flight.Source.BBOX,
                "Simulated from " + app.trace.session().capture().name()+" with "+result.scenario().label+". "+c.notes(),c.frames());
        app.trace.showMemory(new FlightIO.Session(modeled,snap.reason()==0 ? null : snap.triggerMs(),snap.title()));
        app.select(0);
    }
    private void saveBox() {
        Result r = result;
        app.save("sim-"+filename(r)+".bbox", path -> Files.write(path,r.box(),StandardOpenOption.CREATE_NEW));
    }
    private String filename(Result r) {
        return "replay-"+r.rom().id()+"-"+r.anchor()+"ms-"+r.scenario().name().toLowerCase(java.util.Locale.ROOT)
                + (r.scenario() == Scenario.PRESSURE ? "-"+r.lossKpa()+"kPa" : "");
    }
    private void exportReport() {
        Result r = result;
        var session = app.trace.session();
        app.save(filename(r)+".html",p -> FlightReport.write(p,session,r));
    }
    private void export() {
        Result r = result;
        app.save(filename(r)+".csv",p -> FlightReplay.writeCsv(p,r));
    }
}
