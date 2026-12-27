package com.github.manevolent.atlas.ui.component.sti.flight;

import com.github.manevolent.atlas.logic.subaru.flight.*;
import com.github.manevolent.atlas.logic.subaru.flight.Flight.*;
import com.github.manevolent.atlas.logic.subaru.flight.FlightEvents.Event;
import com.github.manevolent.atlas.ui.component.sti.flight.Scope.*;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.io.IOException;
import java.nio.file.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static com.github.manevolent.atlas.logic.subaru.flight.Flight.Channel.*;
import static com.github.manevolent.atlas.ui.component.sti.flight.Style.*;

final class TraceView extends JPanel {
    final Scope scope = new Scope();
    private final FlightRecorder app;
    private final JPanel side = side();
    private final JButton nativeBtn = button("Native detail", this::nativeDetail);
    private final JComboBox<String> views = new JComboBox<>();
    private final JLabel range = value("",13,DIM);
    private FlightIO.Session saved, session;
    private Path original;
    private List<Event> events;
    private boolean setting;
    private final List<JButton> eventButtons = new ArrayList<>();

    TraceView(FlightRecorder app) {
        super(new BorderLayout(0,10));
        this.app = app;
        setOpaque(false);
        var toolbar = panel(new BorderLayout(), null);
        views.setName("Recording channels");
        views.setPreferredSize(new Dimension(172,32));
        views.setBackground(CARD); views.setForeground(FG);
        views.addActionListener(e -> { if (!setting) refresh(); });
        toolbar.add(row(views,nativeBtn,button("Source info",this::details)), BorderLayout.WEST);
        toolbar.add(row(range, button("Save clip…",this::save),primary("Replay here  →", () -> app.select(1))),BorderLayout.EAST);
        add(toolbar,BorderLayout.NORTH);
        var body = panel(new BorderLayout(12,0), null);
        body.add(scope);
        body.add(scroll(side), BorderLayout.EAST);
        add(body);
        scope.onSeek(this::highlight);
    }

    FlightIO.Session session() { return session; }

    void showMemory(FlightIO.Session s) {
        var c = s.capture();
        String[] keys = {"Tick", "Time", "RPM", "MAP", "ΔP", "Lambda", "FBKC", "Timing Δ", "Faults"};
        Object[][] rows = new Object[c.size()][keys.length];
        for (int i = 0; i < c.size(); i++) {
            var f = c.at(i);
            rows[i] = new Object[]{fmt("%.0f",f.get(TICK)), delta(f.ms()-(s.triggerMs()==null ? 0 : s.triggerMs())),
                    fmt("%.0f",f.get(RPM)),fmt("%.1f",f.get(MAP)),fmt("%.1f",f.get(DIFF)),
                    f.has(LAMBDA) ? fmt("%.3f",f.get(LAMBDA)) : "—",fmt("%.1f",f.get(FBKC)),
                    fmt("%.2f",f.get(DELTA)),fmt("0x%04X",(int)f.get(FAULTS))};
        }
        var table = new JTable(rows,keys);
        table.setDefaultEditor(Object.class,null);
        table.setFont(mono(14)); table.setRowHeight(26);
        table.setPreferredScrollableViewportSize(new Dimension(746,table.getRowHeight()*rows.length));
        table.setSelectionBackground(ACTIVE);
        if (s.triggerMs()!=null) for (int i=0; i<c.size(); i++) if (c.at(i).ms()>=s.triggerMs()) {
            table.setRowSelectionInterval(i,i); break;
        }
        var content = panel(new BorderLayout(0,10),null);
        content.add(label(c.name()+"   /   "+s.triggerLabel(),16,FG,true),BorderLayout.NORTH);
        content.add(new JScrollPane(table));
        content.add(label("Pressure in kPa. Time from "+(s.triggerMs()==null ? "the first sample." : "the trigger. First frame at or after the trigger is selected."),13,DIM,false),BorderLayout.SOUTH);
        JOptionPane.showMessageDialog(this, content,"Decoded recorder memory",JOptionPane.PLAIN_MESSAGE);
    }

    void install(FlightIO.Session s, Path path) {
        saved = null; original = null;
        if (path != null && s.capture().source() == Source.HALTECH && path.toString().toLowerCase(Locale.ROOT).endsWith(".csv"))
            original = path;
        set(s, null);
    }

    private void set(FlightIO.Session s, Long center) {
        session = s;
        app.replay.invalidateResult();
        var c = s.capture();
        events = FlightEvents.find(s);
        Event focus = FlightEvents.focus(s,events);
        long at = center == null ? focus.ms() : center;
        nativeBtn.setVisible(original != null);
        nativeBtn.setText(saved == null ? "Native detail" : "Overview");
        nativeBtn.setToolTipText("Read 16 seconds of original timestamps around the cursor.");
        range.setText(fmt("%,d frames   /   %.2f s",c.size(),(c.at(c.size()-1).ms()-c.at(0).ms())/1000.0));
        setting = true;
        views.removeAllItems();
        boolean rough = c.has(R1);
        if (rough) views.addItem("Roughness counts");
        if (c.source() == Source.BBOX) views.addItem("Recorder memory");
        views.addItem("Engine overview");
        if (c.has(DIFF) || c.has(IPW) || c.has(DUTY)) views.addItem("Fuel system");
        if (c.has(K1)) views.addItem("Cylinder signals");
        if (c.has(TIMING) || c.has(IAT)) views.addItem("Timing & air");
        setting = false;
        rebuildSide();
        long[] ts = c.frames().stream().mapToLong(Flight.Frame::ms).toArray();
        var pins = events.stream().map(ev -> new Pin(ev.ms(),ev.title(),ev == focus ? ORANGE : BLUE)).toList();
        scope.show(ts,tracks(),pins,at,250,s.triggerMs());
        if (ts[ts.length-1]-ts[0] > 11000) scope.window(at, 8500);
        describe();
    }

    void describe() {
        var c = session.capture();
        app.describe(c.source().label.toUpperCase(Locale.ROOT), c.name(),
                c.source() == Source.SYNTHETIC || c.source() == Source.BBOX ? ORANGE : CYAN);
        app.message(switch (c.source()) {
            case HALTECH -> (c.notes().startsWith("50 ms") ? "50 ms overview" : "Native timestamps")
                    + "   /   MAP is absolute. Channels update independently. Click a trace to scrub, scroll to zoom.";
            case SSM2 -> "SSM2   /   Roughness can reset or saturate at 255. These are counters, not a power measurement.";
            case BBOX -> "BBOX   /   Tick time assumes 100 Hz. The header does not identify the source or actual clock rate.";
            case SYNTHETIC -> "Synthetic inputs   /   This recording is a demonstration. No physical ECU was involved.";
        });
    }

    private void refresh() {
        scope.tracks(tracks());
        if ("Cylinder signals".equals(views.getSelectedItem()))
            app.message("Raw knock signal amplitude is not a knock decision or a measurement of cylinder power.");
        else describe();
    }

    private Curve curve(Channel ch, String name, Color color) {
        var c = session.capture(); return Curve.of(name,color,c.size(),i -> c.at(i).get(ch));
    }

    private void single(List<Lane> out, Channel ch, int digits, Color color) {
        if (session.capture().has(ch)) out.add(new Lane(ch.label,ch.unit,digits,false,curve(ch,ch.label,color)));
    }

    private void cylinders(List<Lane> out, String title, List<Channel> channels, int digits) {
        if (channels.stream().noneMatch(session.capture()::has)) return;
        List<Curve> curves = new ArrayList<>();
        for (int i : new int[]{0,2,1,3}) curves.add(curve(channels.get(i), "Cylinder " + (i+1), CYL[i]));
        out.add(new Lane(title,channels.getFirst().unit,digits,true,curves));
    }

    private List<Lane> tracks() {
        var c = session.capture();
        var out = new ArrayList<Lane>();
        switch (String.valueOf(views.getSelectedItem())) {
            case "Cylinder signals" -> {
                single(out,RPM,0,FG);
                cylinders(out,"Knock signal",FlightEvents.KNOCK,0);
                cylinders(out,"Knock trim",FlightEvents.CORRECTION,1);
            }
            case "Roughness counts" -> {
                single(out,RPM,0,FG);
                cylinders(out,"Roughness",FlightEvents.COUNT,0);
                single(out,MAP,1,BLUE);
            }
            case "Timing & air" -> {
                single(out,TIMING,1,CYAN); single(out,MAF,1,BLUE); single(out,IAT,1,ORANGE);
                single(out,ECT,1,PURPLE); single(out,BARO,1,LIME);
            }
            case "Recorder memory" -> {
                single(out,RPM,0,CYAN); single(out,DIFF,1,ORANGE); single(out,FBKC,1,BLUE);
                single(out,FAULTS,0,RED); single(out,DELTA,1,PURPLE);
            }
            case "Fuel system" -> {
                single(out,DIFF,1,ORANGE); single(out,IPW,3,BLUE); single(out,DUTY,1,CYAN);
                single(out,BLEND,1,PURPLE); single(out,AUX,0,LIME);
            }
            default -> {
                single(out,RPM,0,CYAN); single(out,MAP,1,BLUE);
                if (c.has(DIFF)) single(out,DIFF,1,ORANGE);
                else single(out,TPS,1,ORANGE);
                if (c.has(LAMBDA) && c.has(TARGET)) out.add(new Lane("Lambda","λ",3,false,
                        curve(LAMBDA,"Actual",PURPLE),curve(TARGET,"Target",LIME)));
                else if (c.has(LAMBDA)) single(out,LAMBDA,3,PURPLE);
                else single(out,IPW,2,PURPLE);
            }
        }
        return out;
    }

    private void rebuildSide() {
        side.removeAll(); eventButtons.clear();
        push(side,cap("EVENTS   /   " + events.size()),11);
        for (Event ev : events) {
            var b = button("", () -> {
                scope.seek(ev.ms());
                if (scope.to()-scope.from() > 20000) scope.window(ev.ms(),8500);
                highlight(scope.cursor());
            });
            b.setLayout(new BorderLayout(5,3));
            b.setBackground(CARD);
            b.setBorder(new EmptyBorder(8,10,8,10));
            b.putClientProperty("JComponent.minimumWidth",0);
            b.add(label(ev.title(),13,FG,true),BorderLayout.CENTER);
            b.add(value(time(ev.ms()),12,DIM),BorderLayout.EAST);
            b.add(label(ev.detail(),12,DIM,false),BorderLayout.SOUTH);
            b.setToolTipText(ev.title()+" at "+time(ev.ms()));
            b.getAccessibleContext().setAccessibleName(b.getToolTipText());
            push(side,b,5);
            eventButtons.add(b);
        }
        push(side,divider(),12);
        push(side,cap("INTERPRETATION"),6);
        String note = switch (session.capture().source()) {
            case HALTECH -> "Loaded events require at least 2,000 rpm, 140 kPa absolute and 60% throttle. Lambda is compared at the same time with no sensor delay adjustment.";
            case BBOX -> "An event can fall between saved frames. Click Source info for trigger details. A zero lambda field is treated as missing.";
            default -> session.capture().has(R1) ? "Each increase is a change in the factory counter. A decrease marks a reset or discontinuity. A flat trace can also mean monitoring was inactive." : session.capture().notes();
        };
        push(side,paragraph(note,DIM),0);
        side.revalidate(); side.repaint();
    }
    private void highlight(long ms) {
        for (int i = 0; i < eventButtons.size(); i++) {
            var b = eventButtons.get(i);
            boolean near = session.capture().nearest(events.get(i).ms()) == scope.index();
            b.setBackground(near ? ACTIVE : CARD);
            ((JLabel)b.getComponent(0)).setForeground(near ? CYAN : FG);
        }
    }

    private void nativeDetail() {
        long center = scope.cursor();
        if (saved != null) {
            var previous = saved; saved = null; set(previous,center); return;
        }
        Path path = original;
        var previous = session;
        app.job("Reading original timestamps", () -> {
            var c = HaltechLog.readWindow(path,Math.max(0,center-8000),center+8000);
            if (!c.sha256().equals(previous.capture().sha256())) throw new IOException("The original CSV changed. Reopen it first.");
            return new FlightIO.Session(c);
        }, s -> {
            saved = previous;
            set(s,center);
            app.select(0);
        });
    }
    private void save() {
        var c = session.capture();
        int first = c.nearest(scope.from()), last = c.nearest(scope.to());
        if (c.at(first).ms() < scope.from() && first < last) first++;
        if (c.at(last).ms() > scope.to() && last > first) last--;
        var part = session.slice(first,last);
        app.save("atlas-"+c.at(first).ms()+"ms.flight",p -> FlightIO.write(p,part));
    }
    private void details() {
        var c = session.capture();
        StringBuilder text = new StringBuilder(c.name()+"\n"+c.source().label+"   /   "+c.size()+" samples\n\n"
                + c.notes()+"\n\nSource SHA-256 (reported by saved clips)\n"+c.sha256()+"\n\nAt "+time(scope.cursor())+"\n");
        var f = c.at(scope.index());
        for (var ch : Flight.CHANNELS) if (c.has(ch)) text.append(fmt("%-25s %s%n",ch.label,
                f.has(ch) ? fmt("%.4f %s", f.get(ch), ch.unit) : "—"));
        var t = new JTextArea(text.toString(),22,72);
        t.setFont(mono(13)); t.setLineWrap(true); t.setWrapStyleWord(true); t.setEditable(false); t.setCaretPosition(0);
        JOptionPane.showMessageDialog(this,new JScrollPane(t),"Recording details",JOptionPane.PLAIN_MESSAGE);
    }
}
